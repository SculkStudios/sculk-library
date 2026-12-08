package studio.sculk.cache

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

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
) : Cache<K, V> {
    // Supervised so one failed load fails only its own callers, never the owner's scope.
    private val loads = SupervisorJob(requireNotNull(scope.coroutineContext[Job]) { "A cache needs a scope with a Job to own its loads." })
    private val flights = ConcurrentHashMap<K, Flight>()

    init {
        loads.invokeOnCompletion {
            flights.clear()
            store.removeAll()
        }
    }

    private inner class Flight(val key: K) {
        lateinit var result: Deferred<SculkResult<V?>>

        // Zero is final: a flight every caller has left is being cancelled and nobody may join it.
        private val waiters = AtomicInteger(1)

        fun join(): Boolean {
            while (true) {
                val count = waiters.get()
                if (count == 0) return false
                if (waiters.compareAndSet(count, count + 1)) return true
            }
        }

        fun leave() {
            if (waiters.decrementAndGet() == 0 && !result.isCompleted) {
                flights.remove(key, this)
                result.cancel()
            }
        }
    }

    override suspend fun get(key: K, load: suspend (K) -> SculkResult<V?>): SculkResult<V?> {
        if (!loads.isActive) return closed()
        while (true) {
            found(store.read(key))?.let { return it }
            val caller = currentCoroutineContext()
            var cached: CacheLookup<V> = CacheLookup.Missing
            var startedHere = false
            val flight = flights.compute(key) { _, current ->
                if (current != null && !current.result.isCancelled && current.join()) return@compute current
                // A flight that finished between the read above and here has written the store already.
                cached = store.read(key)
                if (cached != CacheLookup.Missing) return@compute null
                startedHere = true
                start(key, caller, load)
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

    private fun start(key: K, caller: CoroutineContext, load: suspend (K) -> SculkResult<V?>): Flight {
        val flight = Flight(key)
        val context = (loadContext ?: caller).minusKey(Job) + loads
        flight.result = CoroutineScope(context).async(start = CoroutineStart.LAZY) { fly(flight, load) }
        return flight
    }

    private suspend fun fly(flight: Flight, load: suspend (K) -> SculkResult<V?>): SculkResult<V?> {
        try {
            val result = try {
                load(flight.key)
            } catch (stray: CancellationException) {
                currentCoroutineContext().ensureActive()
                SculkFailure.OperationFailed("load a cache entry", stray)
            }
            commit(flight, result)
            return result
        } finally {
            flights.remove(flight.key, flight)
        }
    }

    private fun commit(flight: Flight, result: SculkResult<V?>) {
        flights.computeIfPresent(flight.key) { key, current ->
            if (current !== flight) return@computeIfPresent current
            if (result is SculkResult.Success) {
                val value = result.value
                if (value != null || settings.absentFor != null) store.write(key, value)
            }
            null
        }
    }

    private fun found(lookup: CacheLookup<V>): SculkResult<V?>? = when (lookup) {
        is CacheLookup.Present -> SculkResult.success(lookup.value)
        CacheLookup.Absent -> SculkResult.success(null)
        CacheLookup.Missing -> null
    }

    override fun getIfPresent(key: K): CacheLookup<V> = store.read(key)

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
