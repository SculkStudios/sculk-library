@file:OptIn(SculkExperimental::class)

package studio.sculk.execution

import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** One [SculkScope.onClose] registration. */
internal class CloseAction(val timeout: Duration, val run: suspend () -> Unit)

/**
 * The work one close took in one step: [actions] of [scope], newest first, after those of [children] and after the
 * closes below it that were already under way, [pending]. One [DrainPass] at a time runs it. [lock] is the scope tree's.
 */
internal class DrainPlan(
    val scope: SculkScope,
    private val actions: List<CloseAction>,
    val children: List<DrainPlan>,
    val pending: List<ScopeDrain>,
    private val lock: Any,
) {
    // Both guarded by [lock].
    private val left = ArrayDeque(actions)
    private var runner: DrainPass? = null

    /** The action that runs now, or the last one that did. */
    @Volatile
    var current: RunningAction? = null
        private set

    /** Set once the wait for the scope's coroutines is over, however it ended. */
    @Volatile
    var unwound = false

    private val done = Job()

    val isEmpty: Boolean get() = actions.isEmpty() && children.isEmpty() && pending.isEmpty()

    val hasActions: Boolean get() = actions.isNotEmpty()

    /** Whether the actions of this scope and of those below it have run, or the wait for them is over. */
    val finished: Boolean get() = done.isCompleted

    /** How long the scope's coroutines may take to unwind: the largest timeout among its actions. */
    val window: Duration get() = actions.maxOfOrNull { it.timeout } ?: ZERO

    private val longestWindow: Duration get() = maxOf(window, children.maxOfOrNull { it.longestWindow } ?: ZERO)

    // Children and closes already under way run side by side, then each action in turn.
    private val actionTime: Duration
        get() = maxOf(children.maxOfOrNull { it.actionTime } ?: ZERO, pending.maxOfOrNull { it.plan.limit } ?: ZERO) +
            actions.fold(ZERO) { sum, action -> sum + action.timeout }

    /**
     * What all waits for coroutines may take together, beside the time the actions were given and never out of it: what
     * [SculkScope.MAX_CLOSE_TIMEOUT] leaves, and at least [SculkScope.DEFAULT_CLOSE_TIMEOUT].
     */
    val patience: Duration
        get() = minOf(longestWindow, maxOf(SculkScope.DEFAULT_CLOSE_TIMEOUT, SculkScope.MAX_CLOSE_TIMEOUT - actionTime))

    /** The longest this plan may run in all. */
    val limit: Duration get() = patience + minOf(actionTime, SculkScope.MAX_CLOSE_TIMEOUT)

    /** The scopes whose actions are in this plan. */
    fun owners(): List<SculkScope> = children.flatMap { it.owners() } + if (hasActions) listOf(scope) else emptyList()

    /**
     * Makes [pass] the one that runs this plan, instead of another one when [takeOver]. An action the other handed to a
     * thread that never came to it is put back; one that has begun goes on and stays [current]. False when it is not to run it.
     */
    fun claim(pass: DrainPass, takeOver: Boolean): Boolean = synchronized(lock) {
        if (finished || runner === pass || (runner != null && !takeOver)) return false
        runner = pass
        current?.takeUnless { it.begun }?.let {
            left.addFirst(it.action)
            current = null
        }
        true
    }

    fun isRunBy(pass: DrainPass): Boolean = synchronized(lock) { runner === pass }

    /** The next action for [pass], made [current]; null when none is left or another pass took over. */
    fun next(pass: DrainPass, running: (CloseAction) -> RunningAction): RunningAction? = synchronized(lock) {
        if (runner !== pass) return null
        left.removeFirstOrNull()?.let(running)?.also { current = it }
    }

    /** Whether [action] may begin: not when a pass that took over put it back. */
    fun begin(action: RunningAction): Boolean = synchronized(lock) { (current === action).also { if (it) action.begun = true } }

    fun finish() {
        children.forEach(DrainPlan::finish)
        done.complete()
    }

    /** Ends the plan without running it, unless a pass already does; whether it did. */
    fun giveUp(): Boolean = synchronized(lock) { (runner == null).also { if (it) finish() } }

    suspend fun join() = done.join()

    fun isHeldBy(held: HeldUp): Boolean = scope.job in held.jobs ||
        current?.job.let { it != null && it in held.jobs } ||
        children.any { !it.finished && it.isHeldBy(held) } ||
        pending.any { it.isHeldBy(held) }
}

/** A close action on its way; [job] is nobody's child, so an overrun is abandoned rather than waited for. */
internal class RunningAction(val action: CloseAction, context: CoroutineScope, plan: DrainPlan) {
    /** Guarded by the scope tree's lock. */
    @Volatile
    var begun = false

    /** Set once nobody needs to wait for it any more: it ended, or its time did. */
    @Volatile
    var settled = false

    @Volatile
    private var abandoned = false

    val job: Job = context.launch(start = CoroutineStart.LAZY) {
        if (!plan.begin(this@RunningAction)) return@launch
        try {
            action.run()
        } catch (failure: Exception) {
            // Its own cancellation, such as a withTimeout around a write, is a save that did not happen.
            if (failure is CancellationException && abandoned) throw failure
            plan.scope.failures.report(SculkFailure.OperationFailed("run a close action of scope '${plan.scope.name}'", failure))
        }
    }

    fun abandon() {
        abandoned = true
        settled = true
        job.cancel()
    }
}

/**
 * What a thread holds up while a close blocks it: the [jobs] it is running, close actions included, and the drain whose
 * scope it is closing. The close must wait for none of them.
 */
internal class HeldUp private constructor(val jobs: Set<Job>, val thread: Thread?) {
    companion object {
        val NOTHING = HeldUp(emptySet(), null)

        fun byThisThread() = HeldUp(RunningCoroutine.heldByThisThread(), Thread.currentThread())
    }
}

/**
 * The drain one close of [scope] started: it runs [plan] in Async and then [afterwards], which closes the scope's
 * resources. [afterwards] runs once, also when the platform takes the work no more. Create it holding [draining], the
 * lock of the scope tree; [start] it once that is released.
 */
internal class ScopeDrain(
    private val scope: SculkScope,
    val plan: DrainPlan,
    private val held: HeldUp,
    private val draining: HashMap<SculkScope, ScopeDrain>,
    private val afterwards: () -> Unit,
) {
    private val entered = AtomicBoolean()

    // Open until [afterwards] is done, which the job is not when it ends without having run.
    private val over: CompletableJob = Job()

    @Volatile
    private var cleaner: Thread? = null

    private val job = scope.drainScope().launch(scope.execution.dispatcher(ExecutionContext.Async), CoroutineStart.LAZY) {
        if (!entered.compareAndSet(false, true)) return@launch
        try {
            run()
        } finally {
            finish()
        }
    }

    init {
        draining[scope] = this
        job.invokeOnCompletion { cause -> giveUp(cause) }
    }

    /**
     * On a thread that already owns Async, starting the job may only queue it behind the coroutine running there, which
     * may be the very one that waits for it here or in a close above. A worker of its own starts it instead.
     */
    fun start() {
        val executor = scope.execution.executor
        if (!executor.owns(ExecutionContext.Async)) {
            job.start()
            return
        }
        val begin = object : SculkExecutor.Work {
            override fun run() {
                job.start()
            }

            override fun retired() = refused(null)
        }
        try {
            val starter = executor.schedule(ExecutionContext.Async, 0, begin)
            over.invokeOnCompletion { starter.close() }
        } catch (failure: IllegalStateException) {
            refused(failure)
        }
    }

    /** Waits until the plan has run and the scope's resources are closed; starts the drain when its close has not yet. */
    suspend fun join() {
        if (!job.isActive && !over.isCompleted) start()
        over.join()
    }

    /** Blocks the calling thread as [join] does, a little longer than the plan may take at most. */
    fun awaitBlocking() {
        val limit = plan.limit + SAFETY_MARGIN
        if (scope.execution.executor.awaitBlocking(over, limit) || giveUp(null)) return
        job.cancel()
        scope.failures.report(
            SculkFailure.Timeout("Closing scope '${scope.name}'", limit, "Its close actions never finished; its resources closed anyway."),
        )
    }

    /** Whether it cannot end before the code on [held]'s thread returns. */
    fun isHeldBy(held: HeldUp): Boolean = (held.thread != null && cleaner === held.thread) || (!plan.finished && plan.isHeldBy(held))

    private suspend fun run() {
        scope.cancelCoroutines()
        val pass = DrainPass(plan, held)
        val limit = plan.limit
        if (withTimeoutOrNull(limit) { pass.run(plan) } == null && plan.isRunBy(pass)) {
            scope.failures.report(
                SculkFailure.Timeout(
                    "Closing scope '${scope.name}'",
                    limit,
                    "Its remaining close actions were cancelled; its resources closed.",
                ),
            )
        }
        // A blocking close above may have taken the plan over; the resources stay open until it is done with them.
        plan.join()
    }

    // Another close may have started the job meanwhile, and what it started still runs.
    private fun refused(cause: Throwable?) {
        if (!job.isActive) giveUp(cause)
    }

    /** Closes without the actions when the job never ran and reports which were lost; false when it did run. */
    private fun giveUp(cause: Throwable?): Boolean {
        if (!entered.compareAndSet(false, true)) return false
        if (!plan.giveUp()) {
            // A blocking close above runs the plan, and closes these resources with its own.
            leave()
            return true
        }
        val owners = plan.owners()
        if (owners.isNotEmpty()) {
            scope.failures.report(
                SculkFailure.OperationFailed(
                    "run the close actions of ${owners.joinToString { "scope '${it.name}'" }}",
                    cause ?: IllegalStateException("no Async thread took them"),
                    "What they save was not saved; the resources closed without them.",
                ),
            )
        }
        finish()
        return true
    }

    private fun finish() {
        plan.finish()
        cleaner = Thread.currentThread()
        try {
            afterwards()
        } finally {
            cleaner = null
            leave()
        }
    }

    private fun leave() {
        synchronized(draining) { draining.remove(scope) }
        over.complete()
    }

    private companion object {
        val SAFETY_MARGIN = 1.seconds
    }
}

/**
 * One run through a [DrainPlan], by the drain that took it or by a blocking close above, which takes over the plans its
 * own thread holds up: the drains they belong to could only go on once that close returned. Waits for nothing in [held].
 */
internal class DrainPass(plan: DrainPlan, private val held: HeldUp) {
    private val patience = plan.patience

    /** Runs [plan] and returns how long it waited for coroutines to unwind, out of [patience]. */
    suspend fun run(plan: DrainPlan, takeOver: Boolean = false): Duration {
        if (!plan.claim(this, takeOver)) {
            plan.join()
            return ZERO
        }
        try {
            val below = coroutineScope {
                plan.pending.forEach { drain -> launch { finish(drain) } }
                plan.children.map { child -> async { run(child, takeOver) } }.awaitAll().maxOrNull() ?: ZERO
            }
            if (!plan.hasActions) return below
            val waited = below + unwind(plan, minOf(plan.window, patience - below))
            plan.current?.takeUnless { it.settled }?.let { supervise(plan, it) }
            while (true) {
                val scope = CoroutineScope(currentCoroutineContext() + Job())
                supervise(plan, plan.next(this) { RunningAction(it, scope, plan) } ?: break)
            }
            return waited
        } finally {
            if (plan.isRunBy(this)) plan.finish()
        }
    }

    private suspend fun finish(drain: ScopeDrain) {
        if (drain.isHeldBy(held)) run(drain.plan, takeOver = true) else drain.join()
    }

    private suspend fun unwind(plan: DrainPlan, limit: Duration): Duration {
        if (plan.unwound || unheld(plan.scope.job).isEmpty()) return ZERO
        val start = TimeSource.Monotonic.markNow()
        val ended = withTimeoutOrNull(limit) { unheld(plan.scope.job).joinAll() }
        if (ended == null && plan.isRunBy(this)) {
            plan.scope.failures.report(
                SculkFailure.Timeout(
                    "Unwinding the coroutines of scope '${plan.scope.name}'",
                    limit.coerceAtLeast(ZERO),
                    "${unheld(plan.scope.job).sumOf { job -> job.children.count().coerceAtLeast(1) }} were still running their finally " +
                        "blocks; its close actions ran and its resources closed without them.",
                ),
            )
        }
        plan.unwound = true
        return start.elapsedNow()
    }

    private suspend fun supervise(plan: DrainPlan, running: RunningAction) {
        running.job.start()
        val ended = try {
            withTimeoutOrNull(running.action.timeout) { unheld(running.job).joinAll() }
        } catch (cancelled: CancellationException) {
            if (plan.isRunBy(this)) running.abandon()
            throw cancelled
        }
        if (!plan.isRunBy(this)) return
        running.settled = true
        val name = plan.scope.name
        if (ended == null) {
            running.abandon()
            plan.scope.failures.report(
                SculkFailure.Timeout(
                    "A close action of scope '$name'",
                    running.action.timeout,
                    "It was cancelled and the close went on without it.",
                ),
            )
        } else if (!running.begun) {
            val refused = IllegalStateException("the platform refused it")
            plan.scope.failures.report(SculkFailure.OperationFailed("run a close action of scope '$name'", refused))
        }
    }

    // [job] when it can end, or what below it can when this close's own thread holds it up.
    private fun unheld(job: Job): List<Job> = when {
        job.isCompleted -> emptyList()
        job in held.jobs -> job.children.flatMap { unheld(it) }.toList()
        else -> listOf(job)
    }
}
