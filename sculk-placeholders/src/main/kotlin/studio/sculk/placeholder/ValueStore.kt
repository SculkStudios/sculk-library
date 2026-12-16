@file:OptIn(SculkExperimental::class)

package studio.sculk.placeholder

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.runtime.Outage
import studio.sculk.time.SculkClock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/** How a placeholder computes a value: inline on the rendering thread, or loaded in [ExecutionContext.Async]. */
internal sealed interface ValueSource<C : PlaceholderContext, T : Any> {
    class Sync<C : PlaceholderContext, T : Any>(val resolve: C.() -> T?) : ValueSource<C, T>

    class Async<C : PlaceholderContext, T : Any>(val resolve: suspend C.() -> T?, val initial: T?) : ValueSource<C, T>
}

/** Where one value is kept: whose it is, for whom, and with which arguments. */
internal data class Slot(val subject: Any?, val target: Any?, val arguments: List<String>)

/**
 * One slot being computed since [started], by [readers] renders at once; an async placeholder has one at a time.
 * [invalidatedAt] is the last targeted invalidation since it began, kept here because a first read has no entry yet and a
 * small cache may have evicted the one there was. [readStale] is set when an async one was read after an invalidation,
 * which left that reader with the old value and no newer load to wait for. [load] is an async one's coroutine.
 */
private class InFlight(val started: Long) {
    var readers = 0
    var invalidatedAt = 0L
    var readStale = false
    var load: Job? = null
}

/** An audience's cache identity: its UUID pointer, or the audience itself when it has none, as the console does. */
internal fun identity(audience: Audience): Any = audience.getOrDefault(Identity.UUID, null) ?: audience

/**
 * The values of one placeholder, bounded to [capacity] slots, least recently used first out.
 *
 * Every read and write holds [lock] only to look up or replace an entry; resolvers always run
 * outside it, so a slow or re-entrant resolver never blocks another region's render.
 */
internal class ValueStore<C : PlaceholderContext, T : Any>(
    private val refresh: Refresh,
    private val source: ValueSource<C, T>,
    private val capacity: Int,
    private val clock: SculkClock,
    private val scope: SculkScope,
    private val outage: Outage,
    private val changed: (Slot) -> Unit,
) {
    /** [sequence] is taken when the computation started, so an invalidation during it leaves the result stale. */
    private class Entry<T>(
        val value: T?,
        val hasValue: Boolean,
        val sequence: Long,
        val startedAt: Long,
        val lifetime: Long,
        var invalidatedAt: Long,
    )

    private val lock = Any()
    private val entries = object : LinkedHashMap<Slot, Entry<T>>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Slot, Entry<T>>?): Boolean = size > capacity
    }
    private val inFlight = HashMap<Slot, InFlight>()
    private var sequence = 0L
    private var everyoneInvalidatedAt = 0L
    private var closed = false

    private val lifetime: Long = when (refresh) {
        Refresh.Live -> 0
        is Refresh.Every -> refresh.interval.inWholeNanoseconds
        Refresh.UntilInvalidated -> Long.MAX_VALUE
    }

    val size: Int get() = synchronized(lock) { entries.size }

    fun read(slot: Slot, context: C): T? = when (source) {
        is ValueSource.Sync -> if (refresh == Refresh.Live) source.resolve(context) else readSync(slot, context, source)
        is ValueSource.Async -> readAsync(slot, context, source)
    }

    private fun readSync(slot: Slot, context: C, source: ValueSource.Sync<C, T>): T? {
        val started = synchronized(lock) {
            entries[slot]?.takeIf(::isFresh)?.let { return it.value }
            val started = ++sequence
            inFlight.getOrPut(slot) { InFlight(started) }.readers++
            started
        }
        val startedAt = clock.monotonicNanos()
        val value = try {
            source.resolve(context)
        } catch (failure: Throwable) {
            synchronized(lock) { finish(slot) }
            throw failure
        }
        store(slot, value, started, startedAt)
        return value
    }

    private fun readAsync(slot: Slot, context: C, source: ValueSource.Async<C, T>): T? {
        val shown: T?
        val flight: InFlight
        synchronized(lock) {
            val entry = entries[slot]
            shown = if (entry?.hasValue == true) entry.value else source.initial
            val running = inFlight[slot]
            if (running != null && maxOf(running.invalidatedAt, everyoneInvalidatedAt) > running.started) running.readStale = true
            if (closed || running != null || (entry != null && isFresh(entry))) return shown
            flight = InFlight(++sequence).apply { readers = 1 }
            inFlight[slot] = flight
        }
        load(slot, context, source, flight)
        return shown
    }

    private fun load(slot: Slot, context: C, source: ValueSource.Async<C, T>, flight: InFlight) {
        val started = flight.started
        val startedAt = clock.monotonicNanos()
        val execution = scope.execution
        val load = try {
            scope.launch(execution.dispatcher(ExecutionContext.Async), CoroutineStart.LAZY) {
                val value = try {
                    source.resolve(context)
                } catch (cancelled: CancellationException) {
                    fail(slot, started, startedAt)
                    throw cancelled
                } catch (failure: Exception) {
                    if (fail(slot, started, startedAt)) outage.failed("loading it threw $failure", failure)
                    return@launch
                } catch (fatal: Throwable) {
                    fail(slot, started, startedAt)
                    throw fatal
                }
                store(slot, value, started, startedAt)
                outage.recovered()
            }
        } catch (rejected: IllegalStateException) {
            synchronized(lock) { inFlight.remove(slot, flight) }
            // The scope closed between the render's check and the launch; nothing loads after shutdown.
            if (!scope.isClosed) throw rejected
            return
        }
        // A load cancelled before it began never reaches store or fail.
        load.invokeOnCompletion { synchronized(lock) { inFlight.remove(slot, flight) } }
        val closedMeanwhile = synchronized(lock) {
            flight.load = load
            closed
        }
        if (closedMeanwhile) return load.cancel()
        // Started by the executor rather than here: any thread that is not a tick thread counts as owning Async, so a
        // render on another plugin's pool would run the resolver itself, waiting for it and outside the executor's limit.
        val begin = object : SculkExecutor.Work {
            override fun run() {
                load.start()
            }

            override fun retired() = load.cancel()
        }
        try {
            val starter = execution.executor.schedule(ExecutionContext.Async, 0, begin)
            load.invokeOnCompletion { starter.close() }
        } catch (refused: IllegalStateException) {
            load.cancel(CancellationException("The executor refused to load ${context.key}.", refused))
        }
    }

    // Call holding [lock]. Ends one computation of [slot] and returns it, for what happened while it ran.
    private fun finish(slot: Slot): InFlight? {
        val flight = inFlight[slot] ?: return null
        if (--flight.readers == 0) inFlight -= slot
        return flight
    }

    private fun store(slot: Slot, value: T?, started: Long, startedAt: Long) {
        val signal = synchronized(lock) {
            val flight = finish(slot)
            if (closed) return
            val previous = entries[slot]
            // Two renders on different regions may compute one value at once; the later computation wins.
            if (previous != null && previous.sequence > started) return
            entries[slot] =
                Entry(value, true, started, startedAt, lifetime, maxOf(flight?.invalidatedAt ?: 0, previous?.invalidatedAt ?: 0))
            when {
                // Whoever read the old value after the invalidation has to come back, or nothing would load the new one.
                flight?.readStale == true -> true

                previous == null || !previous.hasValue -> source is ValueSource.Async

                previous.value == value -> false

                // A synchronous value recomputed after an invalidation was signalled by the invalidation itself.
                else -> source is ValueSource.Async || previous.sequence > maxOf(previous.invalidatedAt, everyoneInvalidatedAt)
            }
        }
        if (signal) changed(slot)
    }

    /**
     * Keeps the last value, and holds the next attempt back for [FAILURE_RETRY] unless invalidated sooner. The
     * [outage] logs the first failure and the recovery, not each retry through a long database outage. False once closed.
     */
    private fun fail(slot: Slot, started: Long, startedAt: Long): Boolean {
        val signal = synchronized(lock) {
            val flight = finish(slot)
            if (closed) return false
            val previous = entries[slot]
            entries[slot] = Entry(
                previous?.value,
                previous?.hasValue ?: false,
                started,
                startedAt,
                FAILURE_RETRY.inWholeNanoseconds,
                maxOf(flight?.invalidatedAt ?: 0, previous?.invalidatedAt ?: 0),
            )
            flight?.readStale == true
        }
        if (signal) changed(slot)
        return true
    }

    /** Marks every slot matching [matches] stale, or every slot when it is null. Stale values stay shown until replaced. */
    fun invalidate(matches: ((Slot) -> Boolean)?) {
        synchronized(lock) {
            val at = ++sequence
            if (matches == null) {
                everyoneInvalidatedAt = at
                return
            }
            entries.forEach { (slot, entry) -> if (matches(slot)) entry.invalidatedAt = at }
            inFlight.forEach { (slot, flight) -> if (matches(slot)) flight.invalidatedAt = at }
        }
    }

    /**
     * Marks [slot] alone stale, by lookup: for a value with no arguments, of which a full cache holds thousands of
     * others. The lookup counts as a use, so it leaves the cache later, as whoever shows it is about to read it again.
     */
    fun invalidate(slot: Slot) {
        synchronized(lock) {
            val at = ++sequence
            entries[slot]?.invalidatedAt = at
            inFlight[slot]?.invalidatedAt = at
        }
    }

    /** Forgets every value and cancels the loads still queued or running, so none asks a service its owner closes next. */
    fun close() {
        val loads = synchronized(lock) {
            closed = true
            entries.clear()
            inFlight.values.mapNotNull(InFlight::load).also { inFlight.clear() }
        }
        loads.forEach(Job::cancel)
    }

    private fun isFresh(entry: Entry<T>): Boolean =
        entry.sequence > maxOf(entry.invalidatedAt, everyoneInvalidatedAt) && clock.monotonicNanos() - entry.startedAt < entry.lifetime

    companion object {
        val FAILURE_RETRY = 5.seconds
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f
    }
}
