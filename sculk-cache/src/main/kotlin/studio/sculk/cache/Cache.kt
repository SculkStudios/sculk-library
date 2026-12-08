package studio.sculk.cache

import studio.sculk.FailureReporter
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import kotlin.coroutines.CoroutineContext

/**
 * Values by key, loaded on a miss and kept under [CacheSettings]. Every backend keeps the same
 * contract; they differ only in where entries live and how they are evicted.
 *
 * A cache belongs to the [SculkScope] it was opened in. Its loads are that scope's children, so
 * closing the scope, or closing the cache earlier, cancels every load in flight and empties the
 * cache. A [get] waiting then, or made afterwards, returns [studio.sculk.SculkFailure.Closed], and a
 * [put] afterwards stores nothing. Every member is thread-safe and may be called from any thread.
 */
@SculkExperimental
public interface Cache<K : Any, V : Any> : SculkHandle {
    /**
     * The value cached for [key], or the result of [load] when nothing is cached. A success with
     * null means [load] found nothing; it is remembered for [CacheSettings.absentFor], if set.
     *
     * Concurrent misses for one key share a single load and all receive its result. A failure, or
     * an exception [load] throws, is never cached and reaches every caller waiting on that load.
     * [load] throwing [kotlin.coroutines.cancellation.CancellationException] without being
     * cancelled, as a `withTimeout` inside it does, is a [studio.sculk.SculkFailure.OperationFailed].
     *
     * [load] runs in the context of the call that started it, without that call's job, or in the
     * cache's `loadContext` when one was given; each caller resumes in its own context. Cancelling a
     * caller only stops it waiting. Once every caller waiting on a load has been cancelled, the load
     * is cancelled and nothing is cached. If something else cancels the load, such as its dispatcher
     * refusing it because the entity it ran on was removed, each caller still waiting loads again in
     * its own context; the caller whose own load was cancelled that way receives
     * [studio.sculk.SculkFailure.OperationFailed] instead of loading forever. A [put] or invalidation of [key] while [load] runs keeps its result out of the
     * cache, though the callers waiting on it still receive it.
     *
     * [load] must not call [get] for the same key on this cache: it would wait for itself.
     */
    public suspend fun get(key: K, load: suspend (K) -> SculkResult<V?>): SculkResult<V?>

    /**
     * The values for [keys], loading every key nothing is cached for with one call of [loadAll], and
     * leaving out keys with no value. Each key behaves as it would in [get]: a key another caller is
     * already loading joins that load instead of being asked of [loadAll] again, a result is cached
     * unless the key is put or invalidated meanwhile, and a key [loadAll] leaves out of its map is a
     * value it did not find. Keys [loadAll] returns that were not asked for are ignored.
     *
     * The first failure among the keys is returned, and loads no other caller waits for are cancelled
     * then; values that already loaded stay cached. A load of a key cancelled by its own context runs
     * again for that key alone, through [loadAll] with one key.
     */
    public suspend fun getAll(keys: Collection<K>, loadAll: suspend (Set<K>) -> SculkResult<Map<K, V?>>): SculkResult<Map<K, V>>

    /** What is cached for [key], without loading. Reading a value counts as an access for [CacheSettings.expireAfterAccess]. */
    public fun getIfPresent(key: K): CacheLookup<V>

    /** Caches [value] for [key], replacing what was there and discarding the result of a load of [key] already running. */
    public fun put(key: K, value: V)

    /** Forgets [key]. A load of [key] already running still answers its callers, but its result is not cached. */
    public fun invalidate(key: K)

    /** Forgets every key, as [invalidate] does for one. */
    public fun invalidateAll()

    /**
     * Forgets every key for which [predicate] is true, as [invalidate] does for one. Visits every
     * entry, so it costs time in proportion to the cache's size. [predicate] runs while the cache
     * holds a lock: it must be quick and must not use this cache.
     */
    public fun invalidateIf(predicate: (K) -> Boolean)

    /** About how many entries the cache holds; it may still count some that have expired. */
    public fun estimatedSize(): Long

    /** Lookups, loads, evictions and refreshes since the cache opened. */
    public fun stats(): CacheStats

    @SculkExperimental
    public companion object {
        /**
         * A cache held in this process's memory that evicts the least recently used entry when
         * full, owned by [scope]. [clock] decides when entries expire; [loadContext], when not null, is where every
         * load runs instead of its first caller's context. A reload [CacheSettings.refreshAfterWrite]
         * started that fails is reported to [onFailure], which defaults to the scope's.
         */
        public fun <K : Any, V : Any> open(
            scope: SculkScope,
            settings: CacheSettings,
            clock: SculkClock = SculkClock.SYSTEM,
            loadContext: CoroutineContext? = null,
            onFailure: FailureReporter = scope.failures,
        ): Cache<K, V> = storeBackedCache(scope, settings, LocalStore(settings, clock), loadContext, onFailure)
    }
}
