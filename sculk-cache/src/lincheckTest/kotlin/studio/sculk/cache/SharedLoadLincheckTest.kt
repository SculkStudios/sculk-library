package studio.sculk.cache

import kotlinx.coroutines.Dispatchers
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.lincheck.blocking
import studio.sculk.lincheck.checkInterleavings
import studio.sculk.lincheck.checkModel
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private val settings = CacheSettings(maximumSize = 8)

// Loads run where they start, on the caller's own thread, so every thread they touch is one the checker controls.
private fun newCache(): Cache<Int, String> =
    Cache.open(SculkScope.root("lincheck", FakeExecutor()) { throw it }, settings, FakeClock(), loadContext = Dispatchers.Unconfined)

@Param(name = "key", gen = IntGen::class, conf = "0:1")
class SharedLoadLincheckTest {
    private val cache = newCache()

    @Operation
    suspend fun get(@Param(name = "key") key: Int): String? = cache.get(key) { SculkResult.success("loaded") }.getOrThrow()

    @Operation
    fun put(@Param(name = "key") key: Int) = cache.put(key, "put")

    @Operation
    fun invalidate(@Param(name = "key") key: Int) = cache.invalidate(key)

    @Operation
    fun peek(@Param(name = "key") key: Int): String? = (cache.getIfPresent(key) as? CacheLookup.Present)?.value

    @Test
    fun `loads, writes and invalidations from many threads behave as some order of them run one at a time`() = checkModel(this::class)

    @Test
    fun `callers racing for one missing key share a single load`() = checkInterleavings {
        val cache = newCache()
        val loads = AtomicInteger()
        val callers = List(3) {
            thread {
                val value = blocking { cache.get(1) { SculkResult.success("loaded ${loads.incrementAndGet()}") }.getOrThrow() }
                assertEquals("loaded 1", value)
            }
        }
        callers.forEach(Thread::join)
        assertEquals(1, loads.get())
    }

    @Test
    fun `a load that began before a write never replaces the written value`() = checkInterleavings {
        val cache = newCache()
        val loader = thread { blocking { cache.get(1) { SculkResult.success("stale") } } }
        val writer = thread { cache.put(1, "fresh") }
        loader.join()
        writer.join()
        val stored = (cache.getIfPresent(1) as CacheLookup.Present).value
        // Either the load finished first and the write replaced it, or the write came first and the load never ran.
        assertEquals("fresh", stored)
    }
}
