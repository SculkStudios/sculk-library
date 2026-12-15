package studio.sculk.task

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.execution.EntityRef
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.execution.ticksOf
import studio.sculk.time.SculkClock
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * Runs [action] every [periodTicks] in [context], first after [initialDelayTicks], until the job is
 * cancelled or the scope closes. Delays below one tick mean the next tick. The next wait starts
 * when [action] finishes, so a slow action is never run twice at once.
 *
 * A run that throws is reported to the scope's failure handler and the schedule continues, as a
 * server's repeating task does; cancel the job to stop it.
 */
@SculkStable
public fun SculkScope.repeating(
    periodTicks: Int,
    context: ExecutionContext = ExecutionContext.Global,
    initialDelayTicks: Int = 1,
    action: suspend () -> Unit,
): Job = startIn(context) {
    delayTicks(initialDelayTicks)
    while (currentCoroutineContext().isActive) {
        runReporting(action)
        delayTicks(periodTicks)
    }
}

/**
 * Runs [action] every [every] in [context], first after [initialDelay], as the tick overload does.
 * Both round up to whole ticks of [SculkExecutor.MILLIS_PER_TICK]; below one tick, zero included,
 * means one tick.
 */
@SculkStable
public fun SculkScope.repeating(
    every: Duration,
    context: ExecutionContext = ExecutionContext.Global,
    initialDelay: Duration = Duration.ZERO,
    action: suspend () -> Unit,
): Job = repeating(ticksOf(every), context, ticksOf(initialDelay), action)

/**
 * Runs [action] every [every] in [context], first after [initialDelay], as the [Duration] overload
 * does, reading [every] again at least once a second's worth of ticks while it waits. A period
 * kept in a reloadable configuration is followed with no restart:
 * `repeating(every = { settings.value.sweepInterval }) { sweep() }`.
 *
 * The time since the last run is measured against the current period, so when the period shrinks
 * below the time already waited, [action] runs at once, and when it grows the wait goes on. [every]
 * runs in [context] at every check, so it must be cheap and must not block, as reading
 * `ConfigFile.value` is. One that throws or returns an infinite span ends the schedule, and the
 * failure is reported.
 */
@SculkExperimental
public fun SculkScope.repeating(
    every: () -> Duration,
    context: ExecutionContext = ExecutionContext.Global,
    initialDelay: Duration = Duration.ZERO,
    action: suspend () -> Unit,
): Job = startIn(context) {
    delayTicks(ticksOf(initialDelay))
    while (currentCoroutineContext().isActive) {
        runReporting(action)
        var waited = 0
        while (true) {
            val period = ticksOf(every())
            if (waited >= period) break
            val step = minOf(period - waited, RECHECK_TICKS)
            delayTicks(step)
            waited += step
        }
    }
}

/**
 * Runs [action] every [periodTicks] on the thread owning [entity], wherever it moves, first after
 * [initialDelayTicks]. The schedule ends by itself when the entity is removed, a player quitting
 * included; cancelling the job or closing the scope ends it earlier. Otherwise as [repeating].
 *
 * The loop for work on one entity: a global task must not touch an entity on Folia and Canvas.
 */
@SculkExperimental
public fun SculkScope.repeating(entity: EntityRef, periodTicks: Int, initialDelayTicks: Int = 1, action: suspend () -> Unit): Job =
    repeating(periodTicks, ExecutionContext.Entity(entity), initialDelayTicks, action)

/** The entity-bound [repeating] with spans rounded up to whole ticks, at least one. */
@SculkExperimental
public fun SculkScope.repeating(
    entity: EntityRef,
    every: Duration,
    initialDelay: Duration = Duration.ZERO,
    action: suspend () -> Unit,
): Job = repeating(entity, ticksOf(every), ticksOf(initialDelay), action)

/** Runs [action] once in [context] after [delayTicks]; below one tick means the next tick. */
@SculkStable
public fun SculkScope.delayed(delayTicks: Int, context: ExecutionContext = ExecutionContext.Global, action: suspend () -> Unit): Job =
    startIn(context) {
        delayTicks(delayTicks)
        action()
    }

/** Runs [action] once in [context] after [after], rounded up to whole ticks; below one tick means the next tick. */
@SculkStable
public fun SculkScope.delayed(after: Duration, context: ExecutionContext = ExecutionContext.Global, action: suspend () -> Unit): Job =
    delayed(ticksOf(after), context, action)

/**
 * Runs [action] on the [cron] schedule in [zone], in [context]. Each wait is recomputed from the
 * [clock], so daylight-saving changes and a slow action never accumulate drift. A run that throws
 * is reported and the schedule continues.
 *
 * Waits pass through the executor in ticks, at most a second's worth at a time, and the [clock] is
 * read again after each: a run starts within about a second of its time even on a lagging server,
 * and a fake executor with a fake clock drives the schedule in tests without real waiting.
 */
@SculkStable
public fun SculkScope.cron(
    cron: CronExpression,
    zone: ZoneId = ZoneId.systemDefault(),
    context: ExecutionContext = ExecutionContext.Global,
    clock: SculkClock = SculkClock.SYSTEM,
    action: suspend () -> Unit,
): Job = startIn(context) { runCron({ cron }, { zone }, clock, action) }

/**
 * Runs [action] on the cron schedule [cron] gives, in the zone [zone] gives, in [context], as the
 * value overload does, reading both again at every check, at least once a second's worth of ticks.
 * A schedule kept in a reloadable configuration follows it with no restart:
 * `cron({ settings.value.awards }, { settings.value.zone }) { award() }`.
 *
 * A change plans the next run afresh from the moment it is seen, so changing the time or the zone
 * never runs [action] by itself, and a run already due under the old schedule is dropped. Both
 * functions run in [context] at every check, so they must be cheap and must not block, as reading
 * `ConfigFile.value` is. One that throws ends the schedule, and the failure is reported.
 */
@SculkExperimental
public fun SculkScope.cron(
    cron: () -> CronExpression,
    zone: () -> ZoneId = ZoneId::systemDefault,
    context: ExecutionContext = ExecutionContext.Global,
    clock: SculkClock = SculkClock.SYSTEM,
    action: suspend () -> Unit,
): Job = launch(execution.dispatcher(context)) {
    // Dispatched, unlike startIn: the first thing to run is the caller's functions, which [context] must own.
    runCron(cron, zone, clock, action)
}

private suspend fun runCron(cron: () -> CronExpression, zone: () -> ZoneId, clock: SculkClock, action: suspend () -> Unit) {
    var schedule = cron()
    var inZone = zone()
    var next = nextRun(schedule, inZone, clock.now())
    while (currentCoroutineContext().isActive) {
        val left = java.time.Duration.between(clock.now(), next)
        if (left.isNegative || left.isZero) {
            runReporting(action)
            next = nextRun(schedule, inZone, clock.now())
            continue
        }
        // Capped so a lagging server, whose ticks run long, rechecks the wall clock every second's worth.
        delayTicks(Math.ceilDiv(left.toMillis(), SculkExecutor.MILLIS_PER_TICK).coerceIn(1, RECHECK_TICKS.toLong()).toInt())
        val newSchedule = cron()
        val newZone = zone()
        if (newSchedule != schedule || newZone != inZone) {
            schedule = newSchedule
            inZone = newZone
            next = nextRun(schedule, inZone, clock.now())
        }
    }
}

private fun nextRun(cron: CronExpression, zone: ZoneId, after: java.time.Instant): java.time.Instant =
    checkNotNull(cron.nextAfter(after.atZone(zone))) { "'$cron' has no future run." }.toInstant()

/**
 * Walks a changing collection [perTick] items per tick, resuming where it left off, and starts
 * over once it reaches the end. For work too large for one tick: refreshing every player's
 * display, auditing every loaded chunk. The first items are read on the next tick, in [context].
 * An item whose action throws is reported and skipped.
 *
 * Each tick takes its items before running any action, without copying the collection, so an action may
 * change the collection. A list with fast random access, as most are, is read from where the last tick
 * left off; any other collection is stepped through up to there first, so prefer a list for a large
 * one. [source] is called once per tick and iterated on the context's thread, so a collection another
 * thread mutates must have iterators that tolerate it, such as a concurrent collection's.
 */
@SculkStable
public fun <T> SculkScope.batches(
    perTick: Int,
    context: ExecutionContext = ExecutionContext.Global,
    source: () -> Collection<T>,
    action: suspend (T) -> Unit,
): Job {
    require(perTick > 0) { "A batch must process at least one item per tick, but was $perTick." }
    return startIn(context) {
        var cursor = 0
        val batch = ArrayList<T>(minOf(perTick, BATCH_INITIAL_CAPACITY))
        while (currentCoroutineContext().isActive) {
            delayTicks(1)
            cursor = takeBatch(source(), cursor, perTick, batch)
            try {
                batch.forEach { runReporting { action(it) } }
            } finally {
                batch.clear()
            }
            cursor += perTick
        }
    }
}

/** Fills [into] with up to [perTick] items from [cursor] on, starting over when [cursor] is past the end; returns the start used. */
private fun <T> takeBatch(items: Collection<T>, cursor: Int, perTick: Int, into: MutableList<T>): Int {
    var iterator = iteratorFrom(items, cursor)
    var start = cursor
    if (!iterator.hasNext()) {
        iterator = items.iterator()
        start = 0
    }
    while (into.size < perTick && iterator.hasNext()) into += iterator.next()
    return start
}

/** An iterator past the first [cursor] items, with nothing left when there are no more. */
private fun <T> iteratorFrom(items: Collection<T>, cursor: Int): Iterator<T> {
    if (items is List<T> && items is RandomAccess) {
        if (cursor >= items.size) return emptyList<T>().iterator()
        return try {
            items.listIterator(cursor)
        } catch (_: IndexOutOfBoundsException) {
            // Another thread shrank a concurrent list between its size and its iterator: the same as reaching its end.
            emptyList<T>().iterator()
        }
    }
    val iterator = items.iterator()
    var skipped = 0
    while (skipped < cursor && iterator.hasNext()) {
        iterator.next()
        skipped++
    }
    return iterator
}

private const val BATCH_INITIAL_CAPACITY = 64

/**
 * Collapses bursts: [action] runs once, [waitTicks] after the last [trigger] of a burst. For
 * saving after a run of edits or reloading after several file events.
 *
 * A trigger only ever cancels a wait, never a run in progress: a burst that arrives while
 * [action] runs schedules one more run after it. Runs never overlap. Thread-safe.
 */
@SculkStable
public class Debouncer(
    private val scope: SculkScope,
    private val waitTicks: Int,
    private val context: ExecutionContext = ExecutionContext.Global,
    private val action: suspend () -> Unit,
) {
    /** Waits [wait], rounded up to whole ticks and at least one, after the last trigger of a burst. */
    public constructor(scope: SculkScope, wait: Duration, context: ExecutionContext = ExecutionContext.Global, action: suspend () -> Unit) :
        this(scope, ticksOf(wait), context, action)

    private val lock = Any()
    private val running = Mutex()
    private var waiting: Job? = null

    /** Starts or restarts the wait; [action] runs once the triggers stop for the wait. Callable from any thread. */
    public fun trigger() {
        synchronized(lock) {
            waiting?.cancel()
            var self: Job? = null
            self = scope.delayed(waitTicks, context) {
                val claimed = synchronized(lock) { (waiting === self).also { if (it) waiting = null } }
                if (claimed) running.withLock { action() }
            }
            waiting = self
        }
    }

    /** Cancels a pending run. A run already in progress finishes. */
    public fun cancel() {
        synchronized(lock) {
            waiting?.cancel()
            waiting = null
        }
    }
}

/**
 * Lets [action] run at most once per [intervalTicks]: the first [trigger] runs it, later ones
 * inside the interval are dropped. Thread-safe.
 */
@SculkStable
public class Throttler(
    private val scope: SculkScope,
    private val intervalTicks: Int,
    private val clock: SculkClock = SculkClock.SYSTEM,
    private val context: ExecutionContext = ExecutionContext.Global,
    private val action: suspend () -> Unit,
) {
    /** Allows a run every [interval], rounded up to whole ticks and at least one. */
    public constructor(
        scope: SculkScope,
        interval: Duration,
        clock: SculkClock = SculkClock.SYSTEM,
        context: ExecutionContext = ExecutionContext.Global,
        action: suspend () -> Unit,
    ) : this(scope, ticksOf(interval), clock, context, action)

    private val nextAllowedNanos = AtomicLong(Long.MIN_VALUE)

    /** Runs [action] unless it ran within the interval; returns whether it was started. */
    public fun trigger(): Boolean {
        val now = clock.monotonicNanos()
        val allowedAt = nextAllowedNanos.get()
        if (allowedAt != Long.MIN_VALUE && now - allowedAt < 0) return false
        val interval = intervalTicks * NANOS_PER_TICK
        if (!nextAllowedNanos.compareAndSet(allowedAt, now + interval)) return false
        scope.launch(scope.execution.dispatcher(context)) { action() }
        return true
    }

    private companion object {
        const val NANOS_PER_TICK = 50_000_000L
    }
}

/**
 * Starts undispatched so the first wait is scheduled from the caller at once: a delay of n ticks
 * is n ticks, not n plus the tick it would take to reach [context] first.
 */
private fun SculkScope.startIn(context: ExecutionContext, block: suspend () -> Unit): Job =
    launch(execution.dispatcher(context), CoroutineStart.UNDISPATCHED) { block() }

private suspend fun runReporting(action: suspend () -> Unit) {
    try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        val context = currentCoroutineContext()
        context[CoroutineExceptionHandler]?.handleException(context, failure) ?: throw failure
    }
}

private const val RECHECK_TICKS = 20
