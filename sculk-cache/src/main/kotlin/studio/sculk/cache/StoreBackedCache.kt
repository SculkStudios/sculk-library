package studio.sculk.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.map
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.LongAdder
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeSource

/**
 * The contract of [Cache.get] over any [CacheStore]. A load in flight is a [Flight] in [flights];
 * it may write to the store only while it is still the flight registered for its key, and that
 * check and the write happen inside one [ConcurrentHashMap.compute] for the key. [put] and every
 * invalidation unregister the key's flight in the same way, so a load that started before them can
 * never store a stale value after them.
 */
internal class StoreBackedCache<K : Any, V : Any>(
    scope: CoroutineScope,
    private val settings: CacheSettings,
    private val store: CacheStore<K, V>,
    private val loadContext: CoroutineContext?,
    private val onFailure: FailureReporter,
) : Cache<K, V> {
    // Supervised so one failed load fails only its own callers, never the owner's scope.
    private val loads = SupervisorJob(requireNotNull(scope.coroutineContext[Job]) { "A cache needs a scope with a Job to own its loads." })
    private val flights = ConcurrentHashMap<K, Flight>()

    private val hits = LongAdder()
    private val misses = LongAdder()
    private val loadSuccesses = LongAdder()
    private val loadFailures = LongAdder()
    private val loadNanos = LongAdder()
    private val refreshes = LongAdder()

    init {
        loads.invokeOnCompletion {
            flights.clear()
            store.removeAll()
        }
    }

    /** A refresh tells [refreshFailed] why it failed, as nobody awaits it; it is null for a load. */
    private inner class Flight(val key: K, val refreshFailed: FailureReporter?) {
        val refresh: Boolean get() = refreshFailed != null
        lateinit var result: Deferred<SculkResult<V?>>

        // Zero is final: a flight every caller has left is being cancelled and nobody may join it.
        // A refresh starts with nobody waiting and keeps its own count, so callers leaving never cancel it.
        private val waiters = AtomicInteger(1)

        fun join(): Boolean {
            while (true) {
                val count = waiters.get()
                if (count == 0) return false
                if (waiters.compareAndSet(count, count + 1)) return true
            }
        }

        fun leave() {
            if (waiters.decrementAndGet() == 0 && (!result.isCompleted || result.isCancelled)) {
                flights.remove(key, this)
                result.cancel()
            }
        }
    }

    /**
     * One [Cache.getAll] call's load of the keys nobody else was loading; each key's [Flight] awaits it.
     * Another caller may join a key's flight and start it before the call has gathered every key, so
     * the load waits until [seal] says which keys it loads.
     */
    private inner class Batch(context: CoroutineContext, loadAll: suspend (Set<K>) -> SculkResult<Map<K, V?>>) {
        val keys = LinkedHashSet<K>()
        private val asked = CompletableDeferred<Set<K>>()
        private val open = AtomicInteger()
        val result: Deferred<SculkResult<Map<K, V?>>> = CoroutineScope(context).async(start = CoroutineStart.LAZY) {
            val sealed = asked.await()
            timed { loadAll(sealed) }
        }

        fun value(key: K): suspend (K) -> SculkResult<V?> = { result.await().map { it[key] } }

        private val reported = AtomicBoolean()

        // Every key's flight fails with the batch; one report says it.
        fun report(failure: SculkFailure) {
            if (reported.compareAndSet(false, true)) onFailure.report(failure)
        }

        fun seal() {
            asked.complete(keys.toSet())
            // A lazy child that never starts would stay a child of the cache's job for good.
            if (keys.isEmpty()) result.cancel()
        }

        // Once no key's flight needs the load any more, nobody can: cancel it if it is still running.
        // Counted in full before any handler can run, so an early finisher never sees zero.
        fun follow(flights: List<Flight>) {
            open.set(flights.size)
            flights.forEach { flight -> flight.result.invokeOnCompletion { if (open.decrementAndGet() == 0) result.cancel() } }
        }
    }

    override suspend fun get(key: K, load: suspend (K) -> SculkResult<V?>): SculkResult<V?> {
        if (!loads.isActive) return closed()
        val caller = currentCoroutineContext()
        val timedLoad: suspend (K) -> SculkResult<V?> = { timed { load(it) } }
        var counted = false
        while (true) {
            hit(key, store.read(key), timedLoad, caller)?.let { return it }
            if (!counted) misses.increment()
            counted = true
            var cached: CacheLookup<V> = CacheLookup.Missing
            var startedHere = false
            val flight = flights.compute(key) { _, current ->
                if (current != null && !current.result.isCancelled && current.join()) return@compute current
                // A flight that finished between the read above and here has written the store already.
                cached = store.read(key)
                if (cached != CacheLookup.Missing) return@compute null
                startedHere = true
                start(key, caller, timedLoad)
            } ?: return checkNotNull(found(cached))
            try {
                // Started outside compute: a dispatcher that runs it inline must not re-enter the map's lock.
                flight.result.start()
                return flight.result.await()
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (!loads.isActive) return closed()
                // A context that cancels this caller's own load would cancel every retry too: fail, never spin.
                if (startedHere) return SculkFailure.OperationFailed("load a cache entry", cancelled)
                // The load's own context cancelled it while this caller still waits: load again here.
            } finally {
                flight.leave()
            }
        }
    }

    override suspend fun getAll(keys: Collection<K>, loadAll: suspend (Set<K>) -> SculkResult<Map<K, V?>>): SculkResult<Map<K, V>> {
        if (!loads.isActive) return closed()
        val one: suspend (K) -> SculkResult<V?> = { key -> timed { loadAll(setOf(key)).map { it[key] } } }
        val caller = currentCoroutineContext()
        val values = LinkedHashMap<K, V>()
        val waiting = LinkedHashMap<K, Flight>()
        val started = ArrayList<Flight>()
        val batch = Batch(context(caller), loadAll)
        val refreshing = ArrayList<Flight>()
        val refresh = Batch(context(caller), loadAll)
        var collected = false
        try {
            for (key in keys.toSet()) {
                val lookup = store.read(key)
                if (lookup != CacheLookup.Missing) {
                    hits.increment()
                    if (lookup is CacheLookup.Present) {
                        values[key] = lookup.value
                        claimRefresh(key, caller, refresh.value(key), refresh::report)?.let {
                            refresh.keys += key
                            refreshing += it
                        }
                    }
                    continue
                }
                misses.increment()
                var cached: CacheLookup<V> = CacheLookup.Missing
                val flight = flights.compute(key) { _, current ->
                    if (current != null && !current.result.isCancelled && current.join()) return@compute current
                    cached = store.read(key)
                    if (cached != CacheLookup.Missing) return@compute null
                    batch.keys += key
                    start(key, caller, batch.value(key)).also { started += it }
                }
                if (flight == null) {
                    (cached as? CacheLookup.Present)?.let { values[key] = it.value }
                } else {
                    waiting[key] = flight
                }
            }
            refresh.follow(refreshing)
            refresh.seal()
            batch.follow(started)
            batch.seal()
            collected = true
            refreshing.forEach { it.result.start() }
            if (started.isNotEmpty()) batch.result.start()
            started.forEach { it.result.start() }
            for ((key, flight) in waiting) {
                val result = try {
                    flight.result.await()
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (!loads.isActive) return closed()
                    get(key, one)
                }
                when (result) {
                    is SculkResult.Success -> result.value?.let { values[key] = it }
                    is SculkFailure -> return result
                }
            }
            return SculkResult.success(values)
        } finally {
            if (!collected) {
                refreshing.forEach { it.result.cancel() }
                refresh.result.cancel()
                batch.result.cancel()
            }
            waiting.values.forEach { it.leave() }
        }
    }

    /** The result for a lookup that found something, starting a refresh when the value is stale; null for a miss. */
    private fun hit(key: K, lookup: CacheLookup<V>, load: suspend (K) -> SculkResult<V?>, caller: CoroutineContext): SculkResult<V?>? {
        val found = found(lookup) ?: return null
        hits.increment()
        if (lookup is CacheLookup.Present) refreshIfStale(key, load, caller)
        return found
    }

    private fun refreshIfStale(key: K, load: suspend (K) -> SculkResult<V?>, caller: CoroutineContext) {
        claimRefresh(key, caller, load, onFailure)?.result?.start()
    }

    /** The flight refreshing [key] when its value is stale and nothing is loading it yet; the caller starts it. */
    private fun claimRefresh(key: K, caller: CoroutineContext, load: suspend (K) -> SculkResult<V?>, failed: FailureReporter): Flight? {
        val after = settings.refreshAfterWrite ?: return null
        if (!loads.isActive) return null
        val age = store.ageNanos(key) ?: return null
        if (age < after.inWholeNanoseconds) return null
        var started: Flight? = null
        flights.compute(key) { _, current ->
            if (current != null) return@compute current
            // A put or invalidation can win between the stale read and this claim.
            val currentAge = store.ageNanos(key) ?: return@compute null
            if (currentAge < after.inWholeNanoseconds) return@compute null
            start(key, caller, load, failed).also { started = it }
        }
        return started?.also { flight ->
            // A dispatcher can cancel a lazy flight before fly enters its finally block.
            flight.result.invokeOnCompletion { cause -> if (cause != null) flights.remove(key, flight) }
            refreshes.increment()
        }
    }

    private fun context(caller: CoroutineContext): CoroutineContext = (loadContext ?: caller).minusKey(Job) + loads

    private fun start(
        key: K,
        caller: CoroutineContext,
        load: suspend (K) -> SculkResult<V?>,
        refreshFailed: FailureReporter? = null,
    ): Flight {
        val flight = Flight(key, refreshFailed)
        flight.result = CoroutineScope(context(caller)).async(start = CoroutineStart.LAZY) { fly(flight, load) }
        return flight
    }

    private suspend fun fly(flight: Flight, load: suspend (K) -> SculkResult<V?>): SculkResult<V?> {
        try {
            val result = try {
                load(flight.key)
            } catch (stray: CancellationException) {
                currentCoroutineContext().ensureActive()
                SculkFailure.OperationFailed("load a cache entry", stray)
            } catch (error: Exception) {
                loadFailures.increment()
                flight.refreshFailed?.report(SculkFailure.OperationFailed("refresh a cache entry", error))
                throw error
            }
            if (result is SculkFailure) {
                loadFailures.increment()
                flight.refreshFailed?.report(result)
            } else {
                loadSuccesses.increment()
            }
            commit(flight, result)
            return result
        } finally {
            flights.remove(flight.key, flight)
        }
    }

    private suspend fun <T> timed(block: suspend () -> T): T {
        val began = TimeSource.Monotonic.markNow()
        try {
            return block()
        } finally {
            loadNanos.add(began.elapsedNow().inWholeNanoseconds)
        }
    }

    private fun commit(flight: Flight, result: SculkResult<V?>) {
        flights.computeIfPresent(flight.key) { key, current ->
            if (current !== flight) return@computeIfPresent current
            if (result is SculkResult.Success) {
                val value = result.value
                when {
                    value != null || settings.absentFor != null -> store.write(key, value)

                    // A refresh that found nothing must not leave the stale value it was replacing.
                    flight.refresh -> store.remove(key)
                }
            }
            null
        }
    }

    private fun found(lookup: CacheLookup<V>): SculkResult<V?>? = when (lookup) {
        is CacheLookup.Present -> SculkResult.success(lookup.value)
        CacheLookup.Absent -> SculkResult.success(null)
        CacheLookup.Missing -> null
    }

    override fun getIfPresent(key: K): CacheLookup<V> {
        val lookup = store.read(key)
        val counter = if (lookup == CacheLookup.Missing) misses else hits
        counter.increment()
        return lookup
    }

    override fun stats(): CacheStats = CacheStats(
        hits = hits.sum(),
        misses = misses.sum(),
        loadSuccesses = loadSuccesses.sum(),
        loadFailures = loadFailures.sum(),
        loadTime = loadNanos.sum().nanoseconds,
        evictions = store.evictions(),
        refreshes = refreshes.sum(),
    )

    override fun close() {
        loads.cancel()
    }

    private fun closed(): SculkFailure = SculkFailure.Closed("The cache")

    override fun put(key: K, value: V) {
        if (!loads.isActive) return
        flights.compute(key) { _, _ ->
            store.write(key, value)
            null
        }
    }

    override fun invalidate(key: K) {
        flights.compute(key) { _, _ ->
            store.remove(key)
            null
        }
    }

    override fun invalidateAll() {
        flights.clear()
        store.removeAll()
    }

    override fun invalidateIf(predicate: (K) -> Boolean) {
        flights.keys.removeIf(predicate)
        store.removeIf(predicate)
    }

    override fun estimatedSize(): Long = store.estimatedSize()
}
