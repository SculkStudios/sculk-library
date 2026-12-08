package studio.sculk.cache.caffeine

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Expiry
import studio.sculk.FailureReporter
import studio.sculk.annotation.SculkExperimental
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheLookup
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.CacheStore
import studio.sculk.cache.remainingNanos
import studio.sculk.cache.storeBackedCache
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import java.util.concurrent.atomic.LongAdder
import kotlin.coroutines.CoroutineContext

/**
 * A cache held in this process's memory by Caffeine, with the contract of [Cache]. Caffeine evicts
 * by frequency as well as recency (W-TinyLFU), so when the cache is full the entry it drops may be
 * the newest. The cache is owned by [scope], and reports a failed refresh to [onFailure], as [Cache.open]'s does. [clock] decides when entries expire; [loadContext], when not null, is where every
 * load runs instead of its first caller's context.
 */
@SculkExperimental
public fun <K : Any, V : Any> Cache.Companion.openCaffeine(
    scope: SculkScope,
    settings: CacheSettings,
    clock: SculkClock = SculkClock.SYSTEM,
    loadContext: CoroutineContext? = null,
    onFailure: FailureReporter = scope.failures,
): Cache<K, V> = storeBackedCache(scope, settings, CaffeineStore(settings, clock), loadContext, onFailure)

internal class CaffeineStore<K : Any, V : Any>(settings: CacheSettings, private val clock: SculkClock) : CacheStore<K, V> {
    private class Entry<V : Any>(val value: V?, val writtenAt: Long)

    private val evicted = LongAdder()

    private class SettingsExpiry<K : Any, V : Any>(private val settings: CacheSettings) : Expiry<K, Entry<V>> {
        override fun expireAfterCreate(key: K, entry: Entry<V>, currentTime: Long): Long = remaining(entry, currentTime)

        override fun expireAfterUpdate(key: K, entry: Entry<V>, currentTime: Long, currentDuration: Long): Long =
            remaining(entry, currentTime)

        override fun expireAfterRead(key: K, entry: Entry<V>, currentTime: Long, currentDuration: Long): Long =
            remaining(entry, currentTime)

        private fun remaining(entry: Entry<V>, now: Long): Long =
            settings.remainingNanos(entry.value != null, entry.writtenAt, now, now).coerceAtLeast(0)
    }

    private val entries: com.github.benmanes.caffeine.cache.Cache<K, Entry<V>> = Caffeine.newBuilder()
        .maximumSize(settings.maximumSize)
        .expireAfter(SettingsExpiry<K, V>(settings))
        .ticker(clock::monotonicNanos)
        // Maintenance (eviction, expiry) runs on the calling thread, so the size bound holds when a write returns.
        .executor(Runnable::run)
        .evictionListener<K, Entry<V>> { _, _, cause -> if (cause.wasEvicted()) evicted.increment() }
        .build()

    override fun read(key: K): CacheLookup<V> {
        val entry = entries.getIfPresent(key) ?: return CacheLookup.Missing
        return entry.value?.let { CacheLookup.Present(it) } ?: CacheLookup.Absent
    }

    override fun write(key: K, value: V?) {
        entries.put(key, Entry(value, clock.monotonicNanos()))
    }

    override fun remove(key: K) {
        entries.invalidate(key)
    }

    override fun removeAll() {
        entries.invalidateAll()
    }

    override fun removeIf(predicate: (K) -> Boolean) {
        entries.asMap().keys.removeIf(predicate)
    }

    override fun estimatedSize(): Long {
        entries.cleanUp()
        return entries.estimatedSize()
    }

    // Quietly: reading through the cache would restart expireAfterAccess.
    override fun ageNanos(key: K): Long? =
        entries.policy().getIfPresentQuietly(key)?.takeIf { it.value != null }?.let { clock.monotonicNanos() - it.writtenAt }

    override fun evictions(): Long = evicted.sum()
}
