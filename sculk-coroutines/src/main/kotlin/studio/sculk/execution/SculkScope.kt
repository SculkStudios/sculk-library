@file:OptIn(SculkExperimental::class)

package studio.sculk.execution

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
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
    internal val tree: CloseTree,
) : CoroutineScope,
    SculkHandle {
    public val name: String get() = resources.name

    public val execution: SculkExecution get() = checkNotNull(coroutineContext[SculkExecution])

    /** True once this scope or one above it has begun to close: nothing new starts in it from then on. */
    public val isClosed: Boolean get() = refusing || resources.isClosed

    // Under the tree lock each scope belongs either to its own drain or to an ancestor's plan, never to both.
    private val drains = ArrayList<CloseAction>()
    internal var plan: DrainPlan? = null
        private set
    private var drain: ScopeDrain? = null
    private var closing = false

    // Set on the whole tree below a close as it begins, so that asking costs a read and no walk up to the root.
    @Volatile
    private var refusing = false

    internal val job: Job get() = checkNotNull(coroutineContext[Job])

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
    public fun child(name: String): SculkScope = synchronized(tree) {
        check(!isClosed) { "Scope '${this.name}' is closed; a child of it would never run." }
        val child = attach(resources.child(name), coroutineContext + SupervisorJob(coroutineContext[Job]), this, tree)
        children[child.resources] = child
        child.resources.onClosing {
            synchronized(tree) {
                child.plan = null
                if (child.drain == null) children.remove(child.resources)
            }
        }
        child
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
        return launchJob(context, start, admitted(start, block))
    }

    /** Starts a coroutine with a result in this scope. Starting one after the scope closed throws. */
    public fun <T> async(
        context: CoroutineContext = EmptyCoroutineContext,
        start: CoroutineStart = CoroutineStart.DEFAULT,
        block: suspend CoroutineScope.() -> T,
    ): Deferred<T> {
        check(!isClosed) { "Scope '$name' is closed; the coroutine would never run." }
        return launchAsync(context, start, admitted(start, block))
    }

    /**
     * Runs [action] in [ExecutionContext.Async] when this scope closes: after its coroutines are
     * cancelled and have finished their `finally` blocks, and before any of its resources close. For
     * the last writes of a scope: flushing a write-behind cache, saving an interrupted countdown, a
     * final stats row. Closing the returned handle cancels the registration.
     *
     * [action] has [timeout] to finish, [DEFAULT_CLOSE_TIMEOUT] unless given and at most
     * [MAX_CLOSE_TIMEOUT]. The wait for the scope's coroutines to unwind is bounded by the largest
     * timeout among its actions and never comes out of the time they were given. An action that throws,
     * is cancelled by a timeout of its own or overruns is reported to the scope's failure handler, as
     * [failures] reports, and an overrun is cancelled; the close goes on either way. The actions of
     * child scopes run first, side by side, then this scope's, newest first. One close waits
     * [MAX_CLOSE_TIMEOUT] at most for all of them, and for coroutines what they leave of it, or
     * [DEFAULT_CLOSE_TIMEOUT] when they leave less.
     *
     * Closing the root scope, which a runtime does when its plugin disables, blocks the closing
     * thread until the actions finish or time out. Closing a child scope returns at once: its
     * coroutines are cancelled and [isClosed] is true, and its resources close in Async once its
     * actions finish, so a tick thread never waits for them. The parent's close waits for that. When
     * the platform takes no more Async work, each refused action is reported. Work already running
     * still has until its deadline. Cancellation cannot stop blocking code that ignores it.
     *
     * A coroutine of the scope, or a close action below it, may close the root scope. That close waits
     * for everything but the caller, which goes on, cancelled, once the resources have closed.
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
        synchronized(tree) {
            check(!isClosed) { "Scope '$name' is closed; the close action would never run." }
            drains += registered
        }
        return SculkHandle { synchronized(tree) { drains.remove(registered) } }
    }

    /**
     * Cancels this scope's coroutines, runs its [onClose] actions and closes its resources. Returns
     * before the resources close for a child scope with actions to run. Concurrent external root
     * callers wait for the first close, including resource cleanup, up to the shutdown bound.
     * Reentrant calls from the closing thread or work the root is waiting for return immediately.
     */
    override fun close() {
        if (parent == null) return tree.closeRoot(resources)
        val own = synchronized(tree) {
            if (closing) return
            closing = true
            val plannedAbove = refusing
            refuse()
            if (plan?.finished == false) return
            if (plannedAbove) null else claim()
        }
        try {
            cancelCoroutines()
        } finally {
            if (own == null) resources.close() else own.start()
        }
    }

    override fun toString(): String = "SculkScope($name)"

    // A direct resource close blocks. A plan already taken by a scope above has finished by the time it reaches here.
    private fun drainBeforeResources() {
        val own = synchronized(tree) {
            if (refusing) return
            refuse()
            claim()
        }
        if (parent == null) tree.announceCaller()
        if (own == null) return cancelCoroutines()
        try {
            if (!resumesBehindCaller()) cancelCoroutines()
        } finally {
            own.start()
            own.awaitBlocking()
        }
    }

    internal fun cancelCoroutines() = coroutineContext.cancel(CancellationException("Scope '$name' closed."))

    // A thread running a coroutine it started inline puts every other one it would resume inline behind that one. Cancelled
    // from here they would not unwind until this close returns, so the drain cancels them from its own thread.
    private fun resumesBehindCaller(): Boolean {
        var ran = false
        CoroutineScope(Dispatchers.Unconfined).launchJob { ran = true }
        return !ran
    }

    // Call holding [tree].
    private fun refuse() {
        if (refusing) return
        refusing = true
        children.values.forEach { it.refuse() }
    }

    // An undispatched start runs the first statements even of a coroutine that is cancelled already, as one is whose
    // scope closed after the check above it. A close waits for the others, which were attached before it cancelled.
    private fun <T> admitted(start: CoroutineStart, block: suspend CoroutineScope.() -> T): suspend CoroutineScope.() -> T {
        if (start != CoroutineStart.UNDISPATCHED) return block
        return {
            ensureActive()
            block()
        }
    }

    // The tree lock covers both taking registrations and publishing their single owner.
    private fun claim(): ScopeDrain? {
        if (plan != null) return null
        val taken = takePlan() ?: return null
        return ScopeDrain(taken, tree).also { drain = it }
    }

    private fun takePlan(): DrainPlan? {
        val below = mutableListOf<DrainPlan>()
        val pending = mutableListOf<ScopeDrain>()
        for (child in children.values) {
            val running = child.drain
            if (running != null) pending += running else child.takePlan()?.let(below::add)
        }
        if (drains.isEmpty() && below.isEmpty() && pending.isEmpty()) return null
        val taken = DrainPlan(this, drains.asReversed().toList(), below, pending)
        drains.clear()
        plan = taken
        return taken
    }

    // Keep a draining child visible to ancestors through its last resource callback. A save closing the root
    // leaves its resources to that root so the saves above it still run before resource cleanup.
    internal fun finishDrain(leaveToRoot: Boolean) {
        try {
            if (parent != null && !leaveToRoot && !resources.isClosed) resources.close()
        } catch (failure: Exception) {
            failures.report(SculkFailure.OperationFailed("close scope '$name'", failure))
        } finally {
            synchronized(tree) {
                drain = null
                if (resources.isClosed) {
                    plan = null
                    parent?.children?.remove(resources)
                }
            }
        }
    }

    internal fun drainScope(): CoroutineScope = CoroutineScope(
        SupervisorJob() + execution + RunningCoroutine(tree) + (coroutineContext[CoroutineExceptionHandler] ?: EmptyCoroutineContext),
    )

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

        /**
         * A scope with no parent, for a plugin or a proxy plugin. [onFailure] receives every
         * uncaught failure of a coroutine in this scope or any child.
         */
        public fun root(name: String, executor: SculkExecutor, onFailure: (Throwable) -> Unit): SculkScope {
            val execution = SculkExecution(executor)
            val handler = CoroutineExceptionHandler { _, error -> onFailure(error) }
            val tree = CloseTree()
            val context = SupervisorJob() + execution + execution.home + handler + RunningCoroutine(tree)
            return attach(ResourceScope.root(name), context, null, tree)
        }

        private fun attach(resources: ResourceScope, context: CoroutineContext, parent: SculkScope?, tree: CloseTree): SculkScope {
            val scope = SculkScope(resources, context, parent, tree)
            resources.onClosing(scope::drainBeforeResources)
            return scope
        }
    }
}
