@file:OptIn(SculkExperimental::class)

package studio.sculk.execution

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.FailureReporter
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.diagnostics.ScopeSnapshot
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async as launchAsync
import kotlinx.coroutines.launch as launchJob

/**
 * A [ResourceScope] with coroutines attached. Closing it first cancels every coroutine started in
 * it, then closes its resources newest first, so no coroutine runs against a resource that is
 * already closed. Plugin, player, entity and session lifetimes are each one.
 *
 * Coroutines start in the platform's home context, [ExecutionContext.Global] on a server and
 * [ExecutionContext.Proxy] on a proxy, unless told otherwise; never silently off-thread.
 * A failure in one coroutine is reported and does not cancel its siblings.
 *
 * [close] does not wait for cancelled coroutines to finish unwinding: on Folia the closing thread
 * may own the region they need. Their `finally` blocks run as their dispatchers allow. A scope with
 * [onClose] actions is the exception: its resources close only once its coroutines have unwound,
 * or the wait for them has timed out.
 */
@SculkStable
public class SculkScope private constructor(
    public val resources: ResourceScope,
    override val coroutineContext: CoroutineContext,
    private val parent: SculkScope?,
    private val draining: HashMap<SculkScope, Job>,
) : CoroutineScope,
    SculkHandle {
    public val name: String get() = resources.name

    public val execution: SculkExecution get() = checkNotNull(coroutineContext[SculkExecution])

    public val isClosed: Boolean get() = closing || resources.isClosed

    // [draining] holds the drains under way, by the scope whose close started each, and is the one lock of the whole
    // tree: a close takes the actions below it and publishes the drain that runs them in one step, so every other close
    // finds either the actions or their drain. Only bookkeeping runs under it. These three are guarded by it.
    private val drains = ArrayList<CloseAction>()
    private var plan: DrainPlan? = null

    @Volatile
    private var closing = false

    /**
     * Reports background failures of resources opened in this scope through the failure handler its
     * root was given, which a platform runtime writes to the plugin's log as a warning. The default
     * `onFailure` of every resource a plugin opens.
     */
    public val failures: FailureReporter
        get() = FailureReporter { failure ->
            val error = SculkFailureException(failure)
            val handler = coroutineContext[CoroutineExceptionHandler]
            if (handler != null) {
                handler.handleException(coroutineContext, error)
            } else {
                Thread.currentThread().let { it.uncaughtExceptionHandler.uncaughtException(it, error) }
            }
        }

    private val children = ConcurrentHashMap<ResourceScope, SculkScope>()

    /** A scope that closes with this one, or earlier on its own. */
    public fun child(name: String): SculkScope {
        check(!closing) { "Scope '${this.name}' is closed; a child of it would never run." }
        val child = attach(resources.child(name), coroutineContext + SupervisorJob(coroutineContext[Job]), this, draining)
        children[child.resources] = child
        child.resources.onClosing { children.remove(child.resources) }
        return child
    }

    /**
     * This scope and every scope below it as they are now, with the coroutines each is running: what
     * `runtime.inspect()` reports and a leak test asserts on.
     */
    @SculkExperimental
    public fun snapshot(): ScopeSnapshot {
        val own = resources.snapshot()
        val childJobs = children.values.mapNotNullTo(HashSet()) { it.coroutineContext[Job] }
        val running = coroutineContext[Job]?.children?.count { !it.isCompleted && it !in childJobs } ?: 0
        val nested = resources.children.map { child -> children[child]?.snapshot() ?: child.snapshot() }
        return ScopeSnapshot(own.name, own.closed, own.resources, running, nested)
    }

    /** Starts a coroutine in this scope. Starting one after the scope closed is a bug and throws. */
    public fun launch(
        context: CoroutineContext = EmptyCoroutineContext,
        start: CoroutineStart = CoroutineStart.DEFAULT,
        block: suspend CoroutineScope.() -> Unit,
    ): Job {
        check(!isClosed) { "Scope '$name' is closed; the coroutine would never run." }
        return launchJob(context, start, block)
    }

    /** Starts a coroutine with a result in this scope. Starting one after the scope closed throws. */
    public fun <T> async(
        context: CoroutineContext = EmptyCoroutineContext,
        start: CoroutineStart = CoroutineStart.DEFAULT,
        block: suspend CoroutineScope.() -> T,
    ): Deferred<T> {
        check(!isClosed) { "Scope '$name' is closed; the coroutine would never run." }
        return launchAsync(context, start, block)
    }

    /**
     * Runs [action] in [ExecutionContext.Async] when this scope closes: after its coroutines are
     * cancelled and have finished their `finally` blocks, and before any of its resources close. For
     * the last writes of a scope: flushing a write-behind cache, saving an interrupted countdown, a
     * final stats row. Closing the returned handle cancels the registration.
     *
     * [action] has [timeout] to finish, [DEFAULT_CLOSE_TIMEOUT] unless given and at most
     * [MAX_CLOSE_TIMEOUT]. The wait for the scope's coroutines to unwind is bounded by the largest
     * timeout among its actions. An action that throws or overruns is reported to the scope's failure
     * handler, as [failures] reports, and an overrun is cancelled; the close goes on either way. The
     * actions of child scopes run first, side by side, then this scope's, newest first. One close
     * waits [MAX_CLOSE_TIMEOUT] at most for all of them.
     *
     * Closing the root scope, which a runtime does when its plugin disables, blocks the closing
     * thread until the actions finish or time out. Closing a child scope returns at once: its
     * coroutines are cancelled and [isClosed] is true, and its resources close in Async once its
     * actions finish, so a tick thread never waits for them. The parent's close waits for that.
     *
     * While a plugin disables, game threads take no more work (THREADING.md, rule 8), so an action
     * must not need `withGlobal`, `withRegion` or `withEntity`. A cancelled coroutine's `finally`
     * block that writes must suspend under `withContext(NonCancellable)`.
     *
     * Throws [IllegalArgumentException] for a [timeout] that is not positive or exceeds
     * [MAX_CLOSE_TIMEOUT], and [IllegalStateException] on a scope that is closed or closing.
     */
    @SculkExperimental
    public fun onClose(timeout: Duration = DEFAULT_CLOSE_TIMEOUT, action: suspend () -> Unit): SculkHandle {
        require(timeout.isPositive() && timeout <= MAX_CLOSE_TIMEOUT) {
            "A close action needs a timeout above zero and at most $MAX_CLOSE_TIMEOUT, not $timeout."
        }
        val registered = CloseAction(timeout, action)
        synchronized(draining) {
            check(!isClosing()) { "Scope '$name' is closed; the close action would never run." }
            drains += registered
        }
        return SculkHandle { synchronized(draining) { drains.remove(registered) } }
    }

    /**
     * Cancels this scope's coroutines, runs its [onClose] actions and closes its resources. Returns
     * before the resources close only for a child scope with actions to run; see [onClose]. When a
     * scope above is closing at the same time and already runs those actions, it also closes the
     * resources after them.
     */
    override fun close() {
        if (parent == null) return resources.close()
        synchronized(draining) {
            if (closing) return
            closing = true
        }
        coroutineContext.cancel(CancellationException("Scope '$name' closed."))
        val async = execution.dispatcher(ExecutionContext.Async)
        val drain = synchronized(draining) {
            // The close of a scope above runs these actions: closing the resources now would take them from under it.
            if (plan?.finished == false) return
            claim(async) {
                closingOnThisThread.set(this)
                try {
                    resources.close()
                } catch (failure: Exception) {
                    failures.report(SculkFailure.OperationFailed("close scope '$name'", failure))
                } finally {
                    closingOnThisThread.remove()
                }
            }
        }
        if (drain == null) resources.close() else startElsewhere(drain)
    }

    override fun toString(): String = "SculkScope($name)"

    // Runs while the resource scope closes, after cancelling: the root waits here; a scope whose actions a close
    // already took, its own or one above it, has nothing left to run.
    private fun drainBeforeResources() {
        val async = execution.dispatcher(ExecutionContext.Async)
        val (drain, bound) = synchronized(draining) {
            val drain = claim(async) {} ?: return
            drain to checkNotNull(plan).bound
        }
        startElsewhere(drain)
        val limit = minOf(bound, MAX_CLOSE_TIMEOUT) + SAFETY_MARGIN
        if (!execution.executor.awaitBlocking(drain, limit)) {
            drain.cancel()
            failures.report(
                SculkFailure.Timeout(
                    "Closing scope '$name'",
                    limit,
                    "Its close actions never finished, as when no Async thread is free; its resources closed anyway.",
                ),
            )
        }
    }

    // Call holding [draining]. Takes every close action in and below this scope and publishes the drain that will run
    // them and then [afterwards]; null when there is nothing to wait for or another close took them. The drain is only
    // created here: the caller starts it once it let go of the lock, and a close above that waits for it starts it too.
    private fun claim(async: CoroutineDispatcher, afterwards: () -> Unit): Job? {
        if (plan != null) return null
        val taken = takePlan()
        if (taken.isEmpty) return null
        val drain = drainScope().launchJob(async, CoroutineStart.LAZY) {
            try {
                drainBounded(taken)
            } finally {
                afterwards()
            }
        }
        draining[this] = drain
        drain.invokeOnCompletion { synchronized(draining) { draining.remove(this) } }
        return drain
    }

    // On a thread that already owns Async, start() may only queue the drain behind the coroutine running there, which
    // may be the very one that waits for it here or in a close above. A worker of its own starts it instead.
    private fun startElsewhere(drain: Job) {
        val executor = execution.executor
        if (!executor.owns(ExecutionContext.Async)) {
            drain.start()
            return
        }
        val begin = object : SculkExecutor.Work {
            override fun run() {
                drain.start()
            }

            override fun retired() = drain.cancel()
        }
        try {
            executor.schedule(ExecutionContext.Async, 0, begin)
        } catch (refused: IllegalStateException) {
            drain.cancel(CancellationException("${executor.platform} refused to close scope '$name' in Async.", refused))
        }
    }

    private suspend fun drainBounded(plan: DrainPlan) {
        if (withTimeoutOrNull(MAX_CLOSE_TIMEOUT) { drain(plan) } == null) {
            failures.report(
                SculkFailure.Timeout(
                    "Closing scope '$name'",
                    MAX_CLOSE_TIMEOUT,
                    "Its remaining close actions were cancelled; its resources closed.",
                ),
            )
        }
    }

    private fun takePlan(): DrainPlan {
        val own = drains.asReversed().toList()
        drains.clear()
        val below = children.values.map { it.takePlan() }.filterNot { it.isEmpty }
        val taken = DrainPlan(this, own, below, pendingBelow())
        if (plan == null && !taken.isEmpty) plan = taken
        return taken
    }

    // Drains of scopes below this one that closed on their own and are still running. A scope never
    // waits for its own drain, which is what closes it.
    private fun pendingBelow(): List<Job> = draining.mapNotNull { (scope, job) ->
        job.takeIf { scope !== this && scope !== closingOnThisThread.get() && scope.isWithin(this) }
    }

    private fun isWithin(ancestor: SculkScope): Boolean = generateSequence(this) { it.parent }.any { it === ancestor }

    private fun isClosing(): Boolean = generateSequence(this) { it.parent }.any { it.isClosed }

    // Outside the scope's own job, which is cancelled by the time a drain starts.
    private fun drainScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + execution + (coroutineContext[CoroutineExceptionHandler] ?: EmptyCoroutineContext))

    private class CloseAction(val timeout: Duration, val action: suspend () -> Unit)

    private class DrainPlan(val scope: SculkScope, val actions: List<CloseAction>, val children: List<DrainPlan>, val pending: List<Job>) {
        // Whether the actions of this scope and of those below it have run, or the wait for them is over.
        @Volatile
        var finished = false

        val isEmpty: Boolean get() = actions.isEmpty() && children.isEmpty() && pending.isEmpty()

        val window: Duration get() = actions.maxOfOrNull { it.timeout } ?: Duration.ZERO

        // Children and closes already under way run side by side, then the unwinding wait, then each action in turn.
        val bound: Duration
            get() = maxOf(children.maxOfOrNull { it.bound } ?: Duration.ZERO, if (pending.isEmpty()) Duration.ZERO else MAX_CLOSE_TIMEOUT) +
                window + actions.fold(Duration.ZERO) { sum, action -> sum + action.timeout }
    }

    @SculkStable
    public companion object {
        /** How long an [onClose] action may take unless it says otherwise: five seconds. */
        @SculkExperimental
        public val DEFAULT_CLOSE_TIMEOUT: Duration = 5.seconds

        /**
         * The longest an [onClose] action may be given, and the longest one close waits for all of
         * them: thirty seconds, inside the stop grace hosting panels give a server and Paper's watchdog.
         */
        @SculkExperimental
        public val MAX_CLOSE_TIMEOUT: Duration = 30.seconds

        private val SAFETY_MARGIN = 1.seconds

        // The scope whose resources this thread closes at the end of its own drain, which must not wait for itself.
        private val closingOnThisThread = ThreadLocal<SculkScope?>()

        /**
         * A scope with no parent, for a plugin or a proxy plugin. [onFailure] receives every
         * uncaught failure of a coroutine in this scope or any child.
         */
        public fun root(name: String, executor: SculkExecutor, onFailure: (Throwable) -> Unit): SculkScope {
            val execution = SculkExecution(executor)
            val handler = CoroutineExceptionHandler { _, error -> onFailure(error) }
            return attach(ResourceScope.root(name), SupervisorJob() + execution + execution.home + handler, null, HashMap())
        }

        private fun attach(
            resources: ResourceScope,
            context: CoroutineContext,
            parent: SculkScope?,
            draining: HashMap<SculkScope, Job>,
        ): SculkScope {
            val scope = SculkScope(resources, context, parent, draining)
            resources.onClosing { context.cancel(CancellationException("Scope '${resources.name}' closed.")) }
            resources.onClosing(scope::drainBeforeResources)
            return scope
        }

        private suspend fun drain(plan: DrainPlan) {
            try {
                runPlan(plan)
            } finally {
                plan.finished = true
            }
        }

        private suspend fun runPlan(plan: DrainPlan) {
            coroutineScope {
                plan.children.forEach { child -> launchJob { drain(child) } }
                plan.pending.forEach { pending -> launchJob { pending.join() } }
            }
            if (plan.actions.isEmpty()) return
            val scope = plan.scope
            val unwinding = scope.coroutineContext[Job]
            if (unwinding != null && withTimeoutOrNull(plan.window) { unwinding.join() } == null) {
                scope.failures.report(
                    SculkFailure.Timeout(
                        "Unwinding the coroutines of scope '${scope.name}'",
                        plan.window,
                        "${unwinding.children.count()} were still running their finally blocks; " +
                            "its close actions ran and its resources closed without them.",
                    ),
                )
            }
            plan.actions.forEach { scope.runCloseAction(it) }
        }

        private suspend fun SculkScope.runCloseAction(close: CloseAction) {
            // Not a child of the drain: an overrun is abandoned rather than waited for.
            val run = CoroutineScope(currentCoroutineContext() + Job()).launchJob {
                try {
                    close.action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    failures.report(SculkFailure.OperationFailed("run a close action of scope '$name'", failure))
                }
            }
            try {
                if (withTimeoutOrNull(close.timeout) { run.join() } == null) {
                    failures.report(
                        SculkFailure.Timeout(
                            "A close action of scope '$name'",
                            close.timeout,
                            "It was cancelled and the close went on without it.",
                        ),
                    )
                }
            } finally {
                run.cancel()
            }
        }
    }
}
