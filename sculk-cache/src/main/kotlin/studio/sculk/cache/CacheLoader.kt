package studio.sculk.cache

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * How a [LoadingCache] loads what it does not hold. [load] has the contract of the function passed to
 * [Cache.get]; [loadAll] that of the one passed to [Cache.getAll], and by default runs [load] for
 * each key in turn, stopping at the first failure. Override it when the source answers many keys in
 * one round trip, such as one `IN` query.
 */
@SculkExperimental
public fun interface CacheLoader<K : Any, V : Any> {
    /** The value for [key], a success holding null when the source has none, or a failure the cache does not store. */
    public suspend fun load(key: K): SculkResult<V?>

    /** Values for [keys], with a null for each key the source has none for; the first failure fails the whole batch. */
    public suspend fun loadAll(keys: Set<K>): SculkResult<Map<K, V?>> {
        val loaded = LinkedHashMap<K, V?>(keys.size)
        for (key in keys) {
            when (val result = load(key)) {
                is SculkResult.Success -> loaded[key] = result.value
                is SculkFailure -> return result
            }
        }
        return SculkResult.success(loaded)
    }
}

/**
 * A [Cache] with its [CacheLoader] bound, from [Cache.withLoader]: [get] and [getAll] load through it,
 * so every caller loads the same way. It is the cache it was made from, not a copy: closing either
 * closes both.
 */
@SculkExperimental
public interface LoadingCache<K : Any, V : Any> : Cache<K, V> {
    /** The loader every [get] and [getAll] without a function of their own uses. */
    public val loader: CacheLoader<K, V>

    /** [Cache.get] with [loader]. */
    public suspend fun get(key: K): SculkResult<V?> = get(key, loader::load)

    /** [Cache.getAll] with [loader]. */
    public suspend fun getAll(keys: Collection<K>): SculkResult<Map<K, V>> = getAll(keys, loader::loadAll)
}

/**
 * This cache with [loader] bound. Bind it where the cache is opened,
 * `Cache.open<UUID, Profile>(scope, settings).withLoader(profiles)`, so no caller loads another way.
 */
@SculkExperimental
public fun <K : Any, V : Any> Cache<K, V>.withLoader(loader: CacheLoader<K, V>): LoadingCache<K, V> = BoundCache(this, loader)

private class BoundCache<K : Any, V : Any>(private val inner: Cache<K, V>, override val loader: CacheLoader<K, V>) :
    LoadingCache<K, V>,
    Cache<K, V> by inner {
    override fun toString(): String = "LoadingCache($inner)"
}
