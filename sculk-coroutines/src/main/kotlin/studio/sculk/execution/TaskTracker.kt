package studio.sculk.execution

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.diagnostics.TaskSnapshot
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bookkeeping every platform executor shares. Each task is claimed exactly once, by running (a
 * one-shot task), by retiring, by its handle or by [shutdown], whichever comes first, so a task
 * never both runs and retires, and work still pending at shutdown is retired rather than dropped:
 * a coroutine waiting on it is cancelled instead of hanging forever.
 *
 * Platforms cancel a disabled plugin's global and async tasks but offer no way to cancel its region
 * or entity tasks, which is why every task is tracked until it finishes.
 */
@SculkInternal
public class TaskTracker(private val description: String, private val recordSites: Boolean = false) {
    private val live = ConcurrentHashMap.newKeySet<Task>()

    @Volatile
    private var closed = false

    /** Tasks scheduled and not yet finished, for diagnostics and leak tests. */
    public val size: Int get() = live.size

    /** One unit of tracked work. Platforms call [run] from their task and [retire] from their retired callback. */
    @SculkInternal
    public inner class Task internal constructor(
        private val work: SculkExecutor.Work,
        private val repeating: Boolean,
        private val context: ExecutionContext?,
        private val site: StackTraceElement?,
    ) {
        private val claimed = AtomicBoolean()

        @Volatile
        internal var cancel: (() -> Unit)? = null

        @OptIn(SculkExperimental::class)
        internal fun snapshot(): TaskSnapshot = TaskSnapshot(context?.toString() ?: "unknown", repeating, site)

        internal fun claim(): Boolean = claimed.compareAndSet(false, true).also { if (it) live.remove(this) }

        /**
         * Runs the work, once for a one-shot task however often it is called, and on every call for a
         * repeating one until it is retired.
         */
        public fun run() {
            if (repeating) {
                if (!claimed.get()) work.run()
            } else if (claim()) {
                work.run()
            }
        }

        /**
         * Tells the work it will not run again, so a coroutine waiting to resume through it is cancelled;
         * nothing happens once a one-shot task ran or the task was retired.
         */
        public fun retire() {
            if (claim()) work.retired()
        }

        internal fun cancelAndRetire() {
            if (!claim()) return
            try {
                cancel?.invoke()
            } finally {
                work.retired()
            }
        }
    }

    /** The tasks still pending, with where they were scheduled when sites are recorded. */
    @OptIn(SculkExperimental::class)
    public fun snapshot(): List<TaskSnapshot> = live.map(Task::snapshot)

    /**
     * Tracks [work] and starts it with [start], which returns how to cancel the platform's task, or
     * null when the platform refused it because its entity is already gone; the work is then retired
     * at once. Throws [IllegalStateException] once [shutdown] has run, and whatever [start] throws. A refusal,
     * which [start] reports as [IllegalStateException], is not thrown when a [shutdown] racing it has retired
     * the work already, so a caller never hears of one task twice. With site recording on, the task
     * remembers the first plugin frame that scheduled it.
     */
    public fun submit(
        work: SculkExecutor.Work,
        repeating: Boolean,
        context: ExecutionContext? = null,
        start: (Task) -> (() -> Unit)?,
    ): SculkHandle {
        check(!closed) { "$description has shut down." }
        val task = Task(work, repeating, context, if (recordSites) CallSites.caller() else null)
        live += task
        val cancel = try {
            start(task)
        } catch (failure: Throwable) {
            // Whoever claims the task tells its work how it ended, once: a shutdown that retired it meanwhile already has.
            if (task.claim() || failure !is IllegalStateException) throw failure
            return SculkHandle.NONE
        }
        if (cancel == null) {
            task.retire()
            return SculkHandle.NONE
        }
        task.cancel = cancel
        // A shutdown racing start() may already have claimed and retired the task before this cancel
        // action existed, so the platform task is cancelled regardless of the claim; cancelling is idempotent.
        if (closed) {
            try {
                cancel()
            } finally {
                task.retire()
            }
        }
        return SculkHandle { if (task.claim()) cancel() }
    }

    /** Refuses new work, cancels every pending task and retires it. Called once, when the runtime closes. */
    public fun shutdown() {
        closed = true
        // Not toList(), which reads the size first and fails when the only task ends before it reads that.
        ArrayList(live).forEach(Task::cancelAndRetire)
    }
}
