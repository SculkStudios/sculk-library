package studio.sculk.execution

import kotlinx.coroutines.Job
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.diagnostics.TaskSnapshot
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

/**
 * The platform's scheduler, seen through ownership. Implemented once per platform; everything else
 * in Sculk schedules through it.
 *
 * Implementations normalise timing at this boundary: a delay below one tick means the next tick,
 * a period below one tick means every tick. [ExecutionContext.Async] delays are wall-clock at
 * [MILLIS_PER_TICK] per tick.
 */
@SculkStable
public interface SculkExecutor {
    /** A name for diagnostics, such as `Paper` or `Folia`. */
    public val platform: String

    /**
     * Region sections are `2^regionShift` chunks wide; two chunks in one section always share an
     * owner, so work grouped by section runs in one region. Folia's and Canvas's `grid-exponent`.
     * Any value on a server with one main thread; unused on a proxy.
     */
    public val regionShift: Int

    /** True when this platform has a thread for [context]. A proxy has no regions or entities. */
    public fun supports(context: ExecutionContext): Boolean

    /** True when the calling thread owns [context] and may touch what it guards directly. */
    public fun owns(context: ExecutionContext): Boolean

    /**
     * Runs [work] in [context] after [delayTicks]. The returned handle cancels it.
     *
     * For [ExecutionContext.Entity], exactly one of [Work.run] and [Work.retired] is called; retired
     * means the entity was removed first. Work of any context still pending when the executor shuts
     * down is retired, never silently dropped. Throws [UnsupportedContextException] for a context the
     * platform does not [support][supports]. A refusal, because the executor has shut down, the plugin
     * is disabled or the region's world is not loaded, is always an [IllegalStateException]; dispatchers
     * cancel the coroutine for it, and let any other exception propagate as a programmer error.
     */
    public fun schedule(context: ExecutionContext, delayTicks: Int, work: Work): SculkHandle

    /** Runs [work] every [periodTicks] in [context], first after [delayTicks], until cancelled or retired. */
    public fun scheduleRepeating(context: ExecutionContext, delayTicks: Int, periodTicks: Int, work: Work): SculkHandle

    /**
     * The tasks scheduled and not yet finished, for diagnostics and leak tests; in development mode
     * each says where it was scheduled. Empty for an executor that does not track its tasks.
     */
    @SculkExperimental
    public fun liveTasks(): List<TaskSnapshot> = emptyList()

    /**
     * Blocks the calling thread until [job] completes or [timeout] passes, and returns whether it
     * completed. A root [SculkScope] waits here for its close actions, which run in other contexts.
     * An executor that runs work only when driven, as a test executor does, runs due work while it
     * waits; one with threads of its own only waits.
     */
    @SculkExperimental
    public fun awaitBlocking(job: Job, timeout: Duration): Boolean {
        val done = CountDownLatch(1)
        job.invokeOnCompletion { done.countDown() }
        return done.await(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)
    }

    /** Work an executor runs. [retired] runs instead of [run] when an entity left before its turn. */
    @SculkStable
    public interface Work {
        /** Runs the work, on a thread that owns the context it was scheduled in. */
        public fun run()

        /**
         * Called in critical code on Paper and its forks: complete outcomes here, never touch the
         * world, load chunks or remove entities.
         */
        public fun retired() {}
    }

    @SculkStable
    public companion object {
        public const val MILLIS_PER_TICK: Long = 50
    }
}

/** A platform was asked for a context it has no thread for, such as a region on a proxy. */
@SculkStable
public class UnsupportedContextException(public val context: ExecutionContext, platform: String) :
    UnsupportedOperationException("$platform cannot run work in $context.")

/**
 * Code ran on a thread that does not own what it touched. [requirement] names what it needed, such
 * as `Global` or `a region thread`. [detail], when given, replaces the generic message, as the
 * development [ThreadChecker] does with the call site and the fix.
 */
@SculkStable
public class WrongContextException(
    public val operation: String,
    public val requirement: String,
    cause: Throwable? = null,
    detail: String? = null,
) : IllegalStateException(
    detail ?: (
        "$operation requires $requirement, but the calling thread does not own it. " +
            "Run it inside withEntity, withRegion or withGlobal for what it touches."
        ),
    cause,
)

/** Throws [WrongContextException] unless the calling thread owns [context]. */
@SculkStable
public fun SculkExecutor.checkOwned(context: ExecutionContext, operation: String) {
    if (!owns(context)) throw WrongContextException(operation, context.toString())
}
