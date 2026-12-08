package studio.sculk.cache

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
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
        val refused = runCatching { cache.get("a") { SculkResult.success(1) } }.exceptionOrNull()
        assertInstanceOf(IllegalStateException::class.java, refused)
    }

    @Test
    fun `closing a cache before its scope empties it, refuses loads and leaves the scope open`() = runTest {
        val plugin = SculkScope.root("plugin", FakeExecutor()) { throw it }
        val cache = Cache.open<String, Int>(plugin, CacheSettings(maximumSize = 10))
        cache.put("a", 1)
        cache.close()
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertInstanceOf(IllegalStateException::class.java, runCatching { cache.get("a") { SculkResult.success(1) } }.exceptionOrNull())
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
