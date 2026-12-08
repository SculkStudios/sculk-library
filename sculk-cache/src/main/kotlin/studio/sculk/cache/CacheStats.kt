package studio.sculk.cache

import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration

/**
 * Counts since a cache opened, from [Cache.stats]. A lookup by [Cache.get], [Cache.getAll] or
 * [Cache.getIfPresent] is a [hits] when a value or a remembered absence was cached and a [misses]
 * otherwise; a [Cache.getAll] counts each key. A load shared by several callers counts once, as a
 * [loadSuccesses] or a [loadFailures], and a [Cache.getAll] load counts once per key it loaded;
 * [loadTime] adds up the time load functions ran, a [Cache.getAll] load once for all its keys. [evictions] are
 * entries dropped because the cache was full or they expired, not invalidated ones; [refreshes] are
 * reloads [CacheSettings.refreshAfterWrite] started. Counts are read one by one, so they need not
 * agree exactly while the cache is busy.
 */
@SculkExperimental
public class CacheStats(
    public val hits: Long,
    public val misses: Long,
    public val loadSuccesses: Long,
    public val loadFailures: Long,
    public val loadTime: Duration,
    public val evictions: Long,
    public val refreshes: Long,
) {
    /** [hits] over all lookups, or 1 before the first. */
    public val hitRate: Double get() = if (hits + misses == 0L) 1.0 else hits.toDouble() / (hits + misses)

    override fun equals(other: Any?): Boolean = other is CacheStats && hits == other.hits && misses == other.misses &&
        loadSuccesses == other.loadSuccesses && loadFailures == other.loadFailures && loadTime == other.loadTime &&
        evictions == other.evictions && refreshes == other.refreshes

    override fun hashCode(): Int = listOf(hits, misses, loadSuccesses, loadFailures, loadTime, evictions, refreshes).hashCode()

    override fun toString(): String = "CacheStats(hits=$hits, misses=$misses, loadSuccesses=$loadSuccesses, " +
        "loadFailures=$loadFailures, loadTime=$loadTime, evictions=$evictions, refreshes=$refreshes)"
}
