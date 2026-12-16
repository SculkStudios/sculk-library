package studio.sculk.cache.valkey

import studio.sculk.FailureReporter
import studio.sculk.SculkResult
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheLookup
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.CacheStats
import studio.sculk.cache.CacheStore
import studio.sculk.cache.remainingNanos
import studio.sculk.cache.storeBackedCache
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import kotlin.coroutines.CoroutineContext

/**
 * A shared cache: [Cache.open]'s contract over this server's copy of the entries, kept by
 * [ReplicaStore], which also hands every local change to [shared]. Changes from other servers
 * arrive through [applyRemote] and pass through the same coordinator as local ones, so an
 * invalidation from elsewhere also keeps a load in flight here from storing its result.
 */
internal class ValkeyCache<K : Any, V : Any>(
    private val scope: SculkScope,
    settings: CacheSettings,
    clock: SculkClock,
    loadContext: CoroutineContext?,
    onFailure: FailureReporter,
    private val shared: ValkeyCaches.Shared<K, V>,
    private val released: (ValkeyCache<K, V>) -> Unit,
) : Cache<K, V> {
    private val store = ReplicaStore(settings, clock, shared)
    private val inner = storeBackedCache(scope, settings, store, loadContext, onFailure)

    override suspend fun get(key: K, load: suspend (K) -> SculkResult<V?>): SculkResult<V?> = inner.get(key, load)

    override suspend fun getAll(keys: Collection<K>, loadAll: suspend (Set<K>) -> SculkResult<Map<K, V?>>): SculkResult<Map<K, V>> =
        inner.getAll(keys, loadAll)

    override fun getIfPresent(key: K): CacheLookup<V> = inner.getIfPresent(key)

    override fun stats(): CacheStats = inner.stats()

    override fun put(key: K, value: V) = inner.put(key, value)

    override fun invalidate(key: K) = inner.invalidate(key)

    override fun invalidateAll() {
        inner.invalidateAll()
        shared.invalidatedAll(scope)
    }

    override fun invalidateIf(predicate: (K) -> Boolean) {
        inner.invalidateIf(predicate)
        // The shared copy is filtered later, off this thread, as Valkey returns its keys.
        shared.invalidatedIf(scope, predicate)
    }

    override fun estimatedSize(): Long = inner.estimatedSize()

    override fun close() {
        inner.close()
        released(this)
    }

    /** A change another server published; [key] and [payload] are as [ValkeyCaches.Shared] encoded them. */
    fun applyRemote(kind: Byte, key: ByteArray, payload: ByteArray) {
        when (kind) {
            ValkeyCaches.INVALIDATE_ALL -> inner.invalidateAll()

            ValkeyCaches.DISCARD_SEEDS -> discardSeeds()

            ValkeyCaches.INVALIDATE -> shared.decodeKey(key)?.let { decoded -> store.fromElsewhere(null) { inner.invalidate(decoded) } }

            ValkeyCaches.WRITE -> {
                val decoded = shared.decodeKey(key) ?: return
                val (value, writtenAt) = shared.decodeEntry(key, payload) ?: return
                store.fromElsewhere(writtenAt) { inner.put(decoded, value) }
            }
        }
    }

    /** Fills this server's copy from Valkey without replacing anything it already holds. */
    fun bootstrap() = shared.bootstrap(scope, store)

    fun discardSeeds() = store.discardSeeds()
}

/**
 * This server's copy of a shared cache: [Cache.open]'s access-ordered map, which also publishes
 * each local write and removal through [shared]. A change applied [fromElsewhere] is stored with
 * its original age and not published again.
 */
internal class ReplicaStore<K : Any, V : Any>(
    private val settings: CacheSettings,
    private val clock: SculkClock,
    private val shared: ValkeyCaches.Shared<K, V>,
) : CacheStore<K, V> {
    private class Entry<V : Any>(val value: V?, val writtenAt: Long, var accessedAt: Long, val seeded: Boolean = false)

    private class Elsewhere(val writtenAtMillis: Long?)

    private val lock = Any()
    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)
    private var evicted = 0L

    // The keys changed here since this copy began filling from Valkey, so a value read there before the change never
    // comes back; null once the filling has ended.
    private var changedWhileSeeding: HashSet<K>? = HashSet()

    // The coordinator calls write and remove on the thread that called put or invalidate, so a
    // thread-local tells this store which changes came from another server.
    private val elsewhere = ThreadLocal<Elsewhere?>()

    fun <T> fromElsewhere(writtenAtMillis: Long?, block: () -> T): T {
        elsewhere.set(Elsewhere(writtenAtMillis))
        try {
            return block()
        } finally {
            elsewhere.remove()
        }
    }

    fun seeding(): Boolean = synchronized(lock) { changedWhileSeeding != null && entries.size < settings.maximumSize }

    /** Skipped candidates cost no space. A seed may never evict an entry written during bootstrap. */
    fun seed(key: K, value: V, writtenAtMillis: Long): Boolean = synchronized(lock) {
        val changed = changedWhileSeeding ?: return false
        if (entries.size >= settings.maximumSize) return false
        if (key in changed || key in entries) return true
        val now = clock.monotonicNanos()
        val writtenAt = now - ageNanos(writtenAtMillis)
        if (settings.remainingNanos(true, writtenAt, now, now) > 0) entries[key] = Entry(value, writtenAt, now, seeded = true)
        entries.size < settings.maximumSize
    }

    // Forgetting even one changed key could bring it back. Stop filling instead of growing past the cache bound.
    private fun changed(key: K) {
        val changes = changedWhileSeeding ?: return
        if (changes.size >= settings.maximumSize && key !in changes) changedWhileSeeding = null else changes.add(key)
    }

    fun discardSeeds() {
        synchronized(lock) {
            changedWhileSeeding = null
            entries.values.removeIf { it.seeded }
        }
    }

    fun seeded() {
        synchronized(lock) { changedWhileSeeding = null }
    }

    private fun ageNanos(writtenAtMillis: Long): Long = (shared.nowMillis() - writtenAtMillis).coerceAtLeast(0) * NANOS_PER_MILLI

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
        val now = clock.monotonicNanos()
        val remote = elsewhere.get()
        if (remote == null) {
            synchronized(lock) { store(key, Entry(value, now, now)) }
            if (value != null) shared.written(key, value, shared.nowMillis())
            return
        }
        val writtenAt = now - (remote.writtenAtMillis?.let(::ageNanos) ?: 0)
        synchronized(lock) {
            val held = entries[key]
            // Another server's older write must not replace a newer value here.
            if (held?.value != null && held.writtenAt > writtenAt) return
            if (settings.remainingNanos(value != null, writtenAt, now, now) <= 0) {
                entries.remove(key)
                changed(key)
                return
            }
            store(key, Entry(value, writtenAt, now))
        }
    }

    private fun store(key: K, entry: Entry<V>) {
        entries[key] = entry
        changed(key)
        val oldest = entries.values.iterator()
        while (entries.size > settings.maximumSize) {
            oldest.next()
            oldest.remove()
            evicted++
        }
    }

    override fun remove(key: K) {
        synchronized(lock) {
            entries.remove(key)
            changed(key)
        }
        if (elsewhere.get() == null) shared.invalidated(key)
    }

    // Also called when the cache's scope closes, so it never touches what Valkey holds.
    override fun removeAll() {
        synchronized(lock) {
            entries.clear()
            changedWhileSeeding = null
        }
    }

    override fun removeIf(predicate: (K) -> Boolean) {
        synchronized(lock) {
            entries.keys.removeIf(predicate)
            changedWhileSeeding = null
        }
    }

    override fun estimatedSize(): Long = synchronized(lock) { entries.size.toLong() }

    // The map lookup moves the entry up the LRU order, as the read just before it did; its expiry clock is untouched.
    override fun ageNanos(key: K): Long? = synchronized(lock) {
        entries[key]?.takeIf { it.value != null }?.let { clock.monotonicNanos() - it.writtenAt }
    }

    override fun evictions(): Long = synchronized(lock) { evicted }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
