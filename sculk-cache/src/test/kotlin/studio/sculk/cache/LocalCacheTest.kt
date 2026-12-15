package studio.sculk.cache

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.time.SculkClock
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class LocalCacheTest : CacheContract() {
    override fun <K : Any, V : Any> create(
        scope: SculkScope,
        settings: CacheSettings,
        clock: SculkClock,
        loadContext: CoroutineContext?,
    ): Cache<K, V> = Cache.open(scope, settings, clock, loadContext)

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `a stale read cannot claim a refresh after a put or invalidation`() = runTest {
        val clock = FakeClock()
        val settings = CacheSettings(10, refreshAfterWrite = 1.seconds)
        val local = LocalStore<String, Int>(settings, clock)
        lateinit var cache: Cache<String, Int>
        val store = object : CacheStore<String, Int> by local {
            override fun ageNanos(key: String): Long? {
                val age = local.ageNanos(key)
                if (age != null && age >= 1.seconds.inWholeNanoseconds) {
                    if (key == "a") cache.put(key, 3) else cache.invalidate(key)
                }
                return age
            }
        }
        val owner = SculkScope.root("plugin", FakeExecutor()) { throw it }
        try {
            cache = storeBackedCache(owner, settings, store, null)
            cache.put("a", 1)
            cache.put("b", 2)
            clock.advance(2.seconds)
            cache.getAll(listOf("a", "b")) { SculkResult.success(mapOf("a" to 1, "b" to 2)) }
            runCurrent()
            assertEquals(0L, cache.stats().refreshes)
            assertEquals(CacheLookup.Present(3), cache.getIfPresent("a"))
            assertEquals(CacheLookup.Missing, cache.getIfPresent("b"))
        } finally {
            owner.close()
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `a store error during batch collection releases earlier refresh claims`() = runTest {
        val clock = FakeClock()
        val settings = CacheSettings(10, refreshAfterWrite = 1.seconds)
        val local = LocalStore<String, Int>(settings, clock)
        val store = object : CacheStore<String, Int> by local {
            override fun read(key: String): CacheLookup<Int> {
                check(key != "b")
                return local.read(key)
            }
        }
        val owner = SculkScope.root("plugin", FakeExecutor()) { throw it }
        try {
            val cache = storeBackedCache(owner, settings, store, null)
            cache.put("a", 1)
            clock.advance(2.seconds)
            assertThrows<IllegalStateException> { cache.getAll(listOf("a", "b")) { error("aborted batch") } }
            cache.get("a") { SculkResult.success(2) }
            runCurrent()
            assertEquals(CacheLookup.Present(2), cache.getIfPresent("a"))
        } finally {
            owner.close()
        }
    }

    @Test
    fun `a full local cache evicts the entry read least recently`() = runTest {
        val cache = Cache.open<String, Int>(SculkScope.root("plugin", FakeExecutor()) { throw it }, CacheSettings(maximumSize = 2))
        cache.put("a", 1)
        cache.put("b", 2)
        cache.getIfPresent("a")
        cache.put("c", 3)
        assertEquals(CacheLookup.Present(1), cache.getIfPresent("a"))
        assertEquals(CacheLookup.Missing, cache.getIfPresent("b"))
        assertEquals(CacheLookup.Present(3), cache.getIfPresent("c"))
    }

    @Test
    fun `a cache in a plugin scope empties and refuses loads once the plugin scope closes`() = runTest {
        val plugin = SculkScope.root("plugin", FakeExecutor()) { throw it }
        val cache = Cache.open<String, Int>(plugin, CacheSettings(maximumSize = 10))
        cache.put("a", 1)
        plugin.close()
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertInstanceOf(SculkFailure.Closed::class.java, cache.get("a") { SculkResult.success(1) })
    }

    @Test
    fun `closing a cache before its scope empties it, refuses loads and leaves the scope open`() = runTest {
        val plugin = SculkScope.root("plugin", FakeExecutor()) { throw it }
        val cache = Cache.open<String, Int>(plugin, CacheSettings(maximumSize = 10))
        cache.put("a", 1)
        cache.close()
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertInstanceOf(SculkFailure.Closed::class.java, cache.get("a") { SculkResult.success(1) })
        assertEquals(false, plugin.isClosed)
        plugin.close()
    }

    @Test
    fun `settings refuse a size below one and durations that are not positive and finite`() {
        assertThrows<IllegalArgumentException> { CacheSettings(maximumSize = 0) }
        assertThrows<IllegalArgumentException> { CacheSettings(maximumSize = 1, expireAfterWrite = Duration.ZERO) }
        assertThrows<IllegalArgumentException> { CacheSettings(maximumSize = 1, expireAfterAccess = (-1).seconds) }
        assertThrows<IllegalArgumentException> { CacheSettings(maximumSize = 1, absentFor = Duration.INFINITE) }
    }
}
