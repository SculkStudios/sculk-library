package studio.sculk.cache

import studio.sculk.FailureReporter
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.SculkScope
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

    /** Drops the entry for [key], live or expired; nothing happens when there is none. */
    public fun remove(key: K)

    /** Drops every entry. */
    public fun removeAll()

    /** Drops each entry whose key matches [predicate], which may run on any thread and must not block. */
    public fun removeIf(predicate: (K) -> Boolean)

    /** Roughly how many entries are held, expired ones included until the store evicts them; for metrics, never for logic. */
    public fun estimatedSize(): Long

    /** Nanoseconds since the value held for [key] was written, without recording an access; null when no value is held. */
    public fun ageNanos(key: K): Long? = null

    /** Entries dropped since the store was made because it was full or they expired. */
    public fun evictions(): Long = 0
}

/** A [Cache] over [store] with the contract of [Cache.get]. */
@SculkInternal
public fun <K : Any, V : Any> storeBackedCache(
    scope: SculkScope,
    settings: CacheSettings,
    store: CacheStore<K, V>,
    loadContext: CoroutineContext?,
    onFailure: FailureReporter = scope.failures,
): Cache<K, V> = StoreBackedCache(scope, settings, store, loadContext, onFailure)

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
