@file:OptIn(SculkExperimental::class)

package studio.sculk.execution

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// Interrupting the waiter cannot grant permission to tear a store down under a writer.
private inline fun waitForClose(limit: Duration, wait: (Duration) -> Boolean): Boolean {
    val end = TimeSource.Monotonic.markNow() + limit
    var interrupted = false
    try {
        while (!end.hasPassedNow()) {
            try {
                return wait(-end.elapsedNow())
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        return false
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
}

/** The root publishes its caller once. A child already joining that caller can change its wait without restarting its saves. */
internal class CloseTree {
    private val closed = CountDownLatch(1)
    private val rootStarted = Job()
    private var interrupted = false

    @Volatile
    private var closer: Thread? = null

    @Volatile
    private var held: Set<Job> = emptySet()

    fun closeRoot(resources: ResourceScope) {
        val first = synchronized(this) {
            if (closed.count == 0L || closer === Thread.currentThread()) return
            (closer == null).also { if (it) closer = Thread.currentThread() }
        }
        if (!first) {
            if (!RunningCoroutine.belongsTo(this)) {
                waitForClose(SculkScope.MAX_CLOSE_TIMEOUT + SculkScope.DEFAULT_CLOSE_TIMEOUT + 1.seconds) {
                    closed.await(it.inWholeNanoseconds, TimeUnit.NANOSECONDS)
                }
            }
            return
        }
        interrupted = Thread.interrupted()
        try {
            resources.close()
        } finally {
            closed.countDown()
            closer = null
            held = emptySet()
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    // An interrupt delivered during the wait must not abort a later resource callback on the same thread.
    fun deferInterrupt() {
        if (closer === Thread.currentThread() && Thread.interrupted()) interrupted = true
    }

    fun announceCaller() {
        held = RunningCoroutine.heldByThisThread()
        rootStarted.complete()
    }

    /** True if this wait excluded the blocked caller. Other children of a held coroutine still have to unwind. */
    suspend fun waitFor(job: Job, cleaner: () -> Thread? = { null }): Boolean {
        if (!rootStarted.isCompleted) {
            select<Unit> {
                job.onJoin {}
                rootStarted.onJoin {}
            }
        }
        if (job.isCompleted) return false
        if (cleaner()?.let { it === closer } == true) return true
        val exclude = held
        suspend fun join(current: Job) {
            if (current !in exclude) current.join() else current.children.forEach { join(it) }
        }
        join(job)
        return job in exclude
    }
}

/** One registration, settled once by completion, refusal or a deadline. A timed out worker may return later. */
internal class CloseAction(val timeout: Duration, private val body: suspend () -> Unit) {
    private val settled = AtomicBoolean()

    @Volatile
    private var worker: Job? = null

    fun start(scope: SculkScope, dispatcher: CoroutineDispatcher): Job {
        // A saturated worker pool can resume the supervisor after the worker returns. The deadline still applies.
        val deadline = TimeSource.Monotonic.markNow() + timeout
        val job = scope.drainScope().async(dispatcher, start = CoroutineStart.LAZY) {
            if (!settled.get() && !deadline.hasPassedNow()) body()
        }
        worker = job
        job.invokeOnCompletion { cause ->
            if (settled.compareAndSet(false, true)) {
                if (deadline.hasPassedNow()) {
                    scope.failures.report(overrun(scope))
                } else if (cause != null) {
                    scope.failures.report(SculkFailure.OperationFailed("run a close action of scope '${scope.name}'", cause))
                }
            }
        }
        if (settled.get()) job.cancel() else job.start()
        return job
    }

    fun overrun(scope: SculkScope) =
        SculkFailure.Timeout("A close action of scope '${scope.name}'", timeout, "The close continued without waiting any longer.")

    fun stop(scope: SculkScope, failure: SculkFailure?) {
        if (settled.compareAndSet(false, true)) {
            worker?.cancel()
            if (failure != null) scope.failures.report(failure)
        }
    }
}

/** An independent drain occurs only at the nearest parent. All budgets are computed once, bottom up. */
internal class DrainPlan(
    val scope: SculkScope,
    val actions: List<CloseAction>,
    val children: List<DrainPlan>,
    val pending: List<ScopeDrain>,
) {
    @Volatile
    var finished = false

    val window = actions.maxOfOrNull { it.timeout } ?: ZERO
    private val longestWindow: Duration = maxOf(window, children.maxOfOrNull { it.longestWindow } ?: ZERO)
    private val actionTime: Duration = maxOf(
        children.maxOfOrNull { it.actionTime } ?: ZERO,
        pending.maxOfOrNull { it.plan.limit } ?: ZERO,
    ) + actions.fold(ZERO) { sum, action -> sum + action.timeout }

    val patience: Duration = minOf(longestWindow, maxOf(SculkScope.DEFAULT_CLOSE_TIMEOUT, SculkScope.MAX_CLOSE_TIMEOUT - actionTime))
    val limit: Duration = patience + minOf(actionTime, SculkScope.MAX_CLOSE_TIMEOUT)

    fun expire() {
        if (finished) return
        pending.forEach { it.expire() }
        children.forEach { it.expire() }
        actions.forEach {
            it.stop(scope, SculkFailure.Timeout("A close action of scope '${scope.name}'", limit, "The close ran out of time."))
        }
        finished = true
    }
}

/** Coordination survives retirement. Only bookkeeping and resource cleanup can fall back to an independent worker. */
private class DrainDispatcher(private val executor: SculkExecutor) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val work = object : SculkExecutor.Work {
            override fun run() = block.run()

            override fun retired() = Dispatchers.IO.dispatch(context, block)
        }
        try {
            executor.schedule(ExecutionContext.Async, 0, work)
        } catch (_: IllegalStateException) {
            work.retired()
        }
    }
}

/** Even when the supervisor owns Async, a blocking save must leave it free to observe the timeout. */
private class SaveDispatcher(private val async: CoroutineDispatcher) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = async.dispatch(context, block)
}

/** One owner runs the plan. Other closes may start it or wait for it, never take actions away from it. */
internal class ScopeDrain(val plan: DrainPlan, private val tree: CloseTree) {
    private val scope = plan.scope
    private val executor = scope.execution.executor
    private val started = AtomicBoolean()
    private val finishing = AtomicBoolean()
    private val over = Job()

    @Volatile
    private var cleaner: Thread? = null

    @Volatile
    private var leaveToRoot = false

    fun start() {
        if (started.get()) return
        val saves = SaveDispatcher(scope.execution.dispatcher(ExecutionContext.Async))
        if (!started.compareAndSet(false, true)) return
        val context = scope.drainScope()
        val watchdog = context.launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
            delay(plan.limit)
            expire()
        }
        over.invokeOnCompletion { watchdog.cancel() }
        val starter = object : SculkExecutor.Work {
            override fun run() = begin(null)

            override fun retired() = begin(IllegalStateException("no Async thread took the close actions"))

            fun begin(refusal: Throwable?) {
                context.launch(DrainDispatcher(executor), CoroutineStart.UNDISPATCHED) {
                    if (finishing.get()) return@launch
                    try {
                        scope.cancelCoroutines()
                        if (withTimeoutOrNull(plan.limit) { runPlan(plan, saves, refusal) } == null) expire()
                    } finally {
                        finish()
                    }
                }
            }
        }
        try {
            val handle = executor.schedule(ExecutionContext.Async, 0, starter)
            over.invokeOnCompletion { handle.close() }
        } catch (failure: IllegalStateException) {
            starter.begin(failure)
        }
    }

    fun awaitBlocking() {
        if (!waitForClose(plan.limit + MARGIN) { executor.awaitBlocking(over, it) }) expire()
        tree.deferInterrupt()
    }

    private suspend fun join() {
        start()
        tree.waitFor(over) { cleaner }
    }

    private suspend fun runPlan(current: DrainPlan, saves: CoroutineDispatcher, refusal: Throwable?): Duration {
        val below = coroutineScope {
            current.pending.forEach { drain -> launch(start = CoroutineStart.UNDISPATCHED) { drain.join() } }
            val branches = current.children.map { child ->
                async(start = CoroutineStart.UNDISPATCHED) { runPlan(child, saves, refusal) }
            }
            branches.maxOfOrNull { it.await() } ?: ZERO
        }
        val waited = below + unwind(current, minOf(current.window, plan.patience - below))
        val owner = current.scope
        for (action in current.actions) {
            if (refusal != null) {
                action.stop(owner, SculkFailure.OperationFailed("run a close action of scope '${owner.name}'", refusal))
                continue
            }
            val job = action.start(owner, saves)
            when (withTimeoutOrNull(action.timeout) { tree.waitFor(job) }) {
                true -> {
                    leaveToRoot = true
                    action.stop(owner, null)
                }

                null -> action.stop(owner, action.overrun(owner))

                false -> Unit
            }
        }
        current.finished = true
        return waited
    }

    private suspend fun unwind(current: DrainPlan, limit: Duration): Duration {
        if (current.actions.isEmpty() || current.scope.job.isCompleted) return ZERO
        val start = TimeSource.Monotonic.markNow()
        if (withTimeoutOrNull(limit) { tree.waitFor(current.scope.job) } == null) {
            current.scope.failures.report(
                SculkFailure.Timeout(
                    "Unwinding the coroutines of scope '${current.scope.name}'",
                    limit.coerceAtLeast(ZERO),
                    "Its close actions ran without waiting any longer for finally blocks.",
                ),
            )
        }
        return start.elapsedNow()
    }

    fun expire() = finish(expired = true)

    private fun finish(expired: Boolean = false) {
        if (!finishing.compareAndSet(false, true)) return
        cleaner = Thread.currentThread()
        try {
            if (expired || !plan.finished) {
                scope.cancelCoroutines()
                plan.expire()
            }
            scope.finishDrain(leaveToRoot)
        } finally {
            cleaner = null
            over.complete()
        }
    }

    private companion object {
        val MARGIN = 1.seconds
    }
}
