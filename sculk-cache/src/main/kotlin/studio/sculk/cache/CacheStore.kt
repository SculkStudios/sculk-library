package studio.sculk.cache

import kotlinx.coroutines.CoroutineScope
import studio.sculk.annotation.SculkInternal
import kotlin.coroutines.CoroutineContext

/**
 * Where a backend keeps entries. Loading, shared loads and invalidation races are handled once,
 * above every store, by [storeBackedCache]; a store only holds entries and expires them under its
 * [CacheSettings]. Every member is called from any thread.
 */
@SculkInternal
public interface CacheStore<K : Any, V : Any> {
    /** The live entry for [key], recording the access; an expired entry reads as [CacheLookup.Missing]. */
    public fun read(key: K): CacheLookup<V>

    /** Stores [value] for [key], or an absence when it is null, timed from now. */
    public fun write(key: K, value: V?)

    public fun remove(key: K)

    public fun removeAll()

    public fun removeIf(predicate: (K) -> Boolean)

    public fun estimatedSize(): Long
}

/** A [Cache] over [store] with the contract of [Cache.get]. */
@SculkInternal
public fun <K : Any, V : Any> storeBackedCache(
    scope: CoroutineScope,
    settings: CacheSettings,
    store: CacheStore<K, V>,
    loadContext: CoroutineContext?,
): Cache<K, V> = StoreBackedCache(scope, settings, store, loadContext)

/**
 * Nanoseconds an entry has left at [now] under these settings, zero or less once it has expired.
 * [writtenAt], [accessedAt] and [now] are readings of one monotonic clock.
 */
@SculkInternal
public fun CacheSettings.remainingNanos(present: Boolean, writtenAt: Long, accessedAt: Long, now: Long): Long {
    if (!present) return absentFor?.let { it.inWholeNanoseconds - (now - writtenAt) } ?: 0
    val afterWrite = expireAfterWrite?.let { it.inWholeNanoseconds - (now - writtenAt) } ?: Long.MAX_VALUE
    val afterAccess = expireAfterAccess?.let { it.inWholeNanoseconds - (now - accessedAt) } ?: Long.MAX_VALUE
    return minOf(afterWrite, afterAccess)
}
