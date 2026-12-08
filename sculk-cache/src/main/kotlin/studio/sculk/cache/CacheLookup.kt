package studio.sculk.cache

import studio.sculk.annotation.SculkExperimental

/** What a cache holds for a key without loading: a value, a remembered absence, or nothing. */
@SculkExperimental
public sealed interface CacheLookup<out V : Any> {
    /** A value that has not expired. */
    @SculkExperimental
    public data class Present<out V : Any>(public val value: V) : CacheLookup<V>

    /** A load found nothing for the key, and the cache remembers that for [CacheSettings.absentFor]. */
    @SculkExperimental
    public data object Absent : CacheLookup<Nothing>

    /** Nothing is cached for the key; a [Cache.get] would load. */
    @SculkExperimental
    public data object Missing : CacheLookup<Nothing>
}
