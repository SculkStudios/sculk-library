package studio.sculk.cache

import studio.sculk.time.SculkClock

/**
 * Entries in an access-ordered map under one lock, evicting the least recently used. Expired
 * entries are dropped when read or evicted, never by a background sweep.
 */
internal class LocalStore<K : Any, V : Any>(private val settings: CacheSettings, private val clock: SculkClock) : CacheStore<K, V> {
    private class Entry<V : Any>(val value: V?, val writtenAt: Long) {
        var accessedAt: Long = writtenAt
    }

    private val lock = Any()
    private var evicted = 0L

    // Access order: every get moves the entry to the end, so the first entry is the least recently used.
    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)

    override fun read(key: K): CacheLookup<V> = synchronized(lock) {
        val entry = entries[key] ?: return CacheLookup.Missing
        val now = clock.monotonicNanos()
        if (settings.remainingNanos(entry.value != null, entry.writtenAt, entry.accessedAt, now) <= 0) {
            entries.remove(key)
            evicted++
            return CacheLookup.Missing
        }
        entry.accessedAt = now
        entry.value?.let { CacheLookup.Present(it) } ?: CacheLookup.Absent
    }

    override fun write(key: K, value: V?) {
        synchronized(lock) {
            entries[key] = Entry(value, clock.monotonicNanos())
            val oldest = entries.values.iterator()
            while (entries.size > settings.maximumSize) {
                oldest.next()
                oldest.remove()
                evicted++
            }
        }
    }

    override fun remove(key: K) {
        synchronized(lock) { entries.remove(key) }
    }

    override fun removeAll() {
        synchronized(lock) { entries.clear() }
    }

    override fun removeIf(predicate: (K) -> Boolean) {
        synchronized(lock) { entries.keys.removeIf(predicate) }
    }

    override fun estimatedSize(): Long = synchronized(lock) { entries.size.toLong() }

    // The map lookup moves the entry up the LRU order, as the read just before it did; its expiry clock is untouched.
    override fun ageNanos(key: K): Long? = synchronized(lock) {
        entries[key]?.takeIf { it.value != null }?.let { clock.monotonicNanos() - it.writtenAt }
    }

    override fun evictions(): Long = synchronized(lock) { evicted }
}
