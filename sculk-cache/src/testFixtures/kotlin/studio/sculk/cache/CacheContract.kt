package studio.sculk.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.time.SculkClock
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The contract of [Cache], run against every backend. A backend's test extends this and creates
 * its cache in [create]; every test here must pass unchanged.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public abstract class CacheContract {
    /** A cache of the backend under test. */
    protected abstract fun <K : Any, V : Any> create(
        scope: SculkScope,
        settings: CacheSettings,
        clock: SculkClock,
        loadContext: CoroutineContext?,
    ): Cache<K, V>

    private val clock = FakeClock()

    /** What reached the owner's failure handler; a test that expects a report clears it. */
    private val reported = CopyOnWriteArrayList<Throwable>()

    // Loads run in their callers' test contexts; the scope only owns them.
    private val owner = SculkScope.root("cache-contract", FakeExecutor()) { reported += it }

    @AfterEach
    public fun closeOwner() {
        owner.close()
        assertEquals(emptyList<Throwable>(), reported.toList())
    }

    /** Loads started by [loading] loaders in this test. */
    private var loads = 0

    private fun TestScope.cache(
        settings: CacheSettings = CacheSettings(maximumSize = 100, expireAfterWrite = 10.seconds),
    ): Cache<String, Int> = create(owner, settings, clock, null)

    /** A loader that counts itself in [loads], runs [first], then answers [result]. */
    private fun loading(result: SculkResult<Int?>, first: suspend () -> Unit = {}): suspend (String) -> SculkResult<Int?> = {
        loads++
        first()
        result
    }

    private fun pass(duration: Duration) = clock.advance(duration)

    private fun value(value: Int?): SculkResult<Int?> = SculkResult.success(value)

    @Test
    public fun `a miss loads once and later reads come from the cache`(): Unit = runTest {
        val cache = cache()
        assertEquals(value(1), cache.get("a", loading(value(1))))
        assertEquals(value(1), cache.get("a", loading(value(2))))
        assertEquals(1, loads)
        assertEquals(CacheLookup.Present(1), cache.getIfPresent("a"))
    }

    @Test
    public fun `concurrent misses for one key share a single load and all receive its value`(): Unit = runTest {
        val cache = cache()
        val gate = CompletableDeferred<Unit>()
        val callers = List(5) { async { cache.get("a", loading(value(7)) { gate.await() }) } }
        runCurrent()
        gate.complete(Unit)
        assertEquals(List(5) { value(7) }, callers.awaitAll())
        assertEquals(1, loads)
    }

    @Test
    public fun `a failed load is not cached and every waiting caller receives the same failure`(): Unit = runTest {
        val cache = cache()
        val gate = CompletableDeferred<Unit>()
        val failure = SculkFailure.InvalidInput("profile", "a stored profile", "a corrupt row")
        val callers = List(3) { async { cache.get("a", loading(failure) { gate.await() }) } }
        runCurrent()
        gate.complete(Unit)
        callers.awaitAll().forEach { assertSame(failure, it) }
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertEquals(value(1), cache.get("a", loading(value(1))))
        assertEquals(2, loads)
    }

    @Test
    public fun `an exception thrown by a load reaches every waiting caller and nothing is cached`(): Unit = runTest {
        val cache = cache()
        val gate = CompletableDeferred<Unit>()
        val broken = loading(value(1)) {
            gate.await()
            error("the loader is broken")
        }
        val errors = supervisorScope {
            val callers = List(3) { async { cache.get("a", broken) } }
            runCurrent()
            gate.complete(Unit)
            callers.map { runCatching { it.await() }.exceptionOrNull() }
        }
        errors.forEach { assertEquals("the loader is broken", it?.message) }
        assertEquals(1, loads)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
    }

    @Test
    public fun `a load that times out by itself fails its callers instead of cancelling them`(): Unit = runTest {
        val cache = cache()
        val timingOut = loading(value(1)) { withTimeout(1.seconds) { awaitCancellation() } }
        val callers = List(2) { async { cache.get("a", timingOut) } }
        advanceTimeBy(2.seconds)
        runCurrent()
        callers.awaitAll().forEach { result ->
            val failure = assertInstanceOf(SculkFailure.OperationFailed::class.java, result)
            assertInstanceOf(TimeoutCancellationException::class.java, failure.cause)
        }
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
    }

    @Test
    public fun `cancelling one waiting caller leaves the shared load running for the others`(): Unit = runTest {
        val cache = cache()
        val gate = CompletableDeferred<Unit>()
        val first = async { cache.get("a", loading(value(1)) { gate.await() }) }
        val second = async { cache.get("a", loading(value(2))) }
        runCurrent()
        first.cancel()
        runCurrent()
        gate.complete(Unit)
        assertEquals(value(1), second.await())
        assertEquals(1, loads)
        assertEquals(CacheLookup.Present(1), cache.getIfPresent("a"))
    }

    @Test
    public fun `cancelling every waiting caller cancels the load and caches nothing`(): Unit = runTest {
        val cache = cache()
        var cancelled = false
        val endless = loading(value(1)) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val callers = List(2) { async { cache.get("a", endless) } }
        runCurrent()
        callers.forEach { it.cancel() }
        runCurrent()
        assertTrue(cancelled)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertEquals(value(3), cache.get("a", loading(value(3))))
    }

    @Test
    public fun `a load cancelled by its own context is loaded again by the callers still waiting`(): Unit = runTest {
        val cache = cache()
        val abandoning = AbandoningDispatcher(StandardTestDispatcher(testScheduler))
        val gate = CompletableDeferred<Unit>()
        val first = async(abandoning) { cache.get("a", loading(value(1)) { gate.await() }) }
        runCurrent()
        val second = async { cache.get("a", loading(value(2))) }
        runCurrent()
        abandoning.abandon = true
        gate.complete(Unit)
        runCurrent()
        assertEquals(value(2), second.await())
        assertTrue(first.isCancelled)
        assertEquals(2, loads)
        assertEquals(CacheLookup.Present(2), cache.getIfPresent("a"))
    }

    @Test
    public fun `a caller whose own load its load context cancels receives a failure instead of loading forever`(): Unit = runTest {
        val abandoning = AbandoningDispatcher(StandardTestDispatcher(testScheduler)).apply { abandon = true }
        val cache = create<String, Int>(owner, CacheSettings(maximumSize = 100), clock, abandoning)
        val answer = cache.get("a", loading(value(1)))
        assertInstanceOf(SculkFailure.OperationFailed::class.java, answer)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
    }

    @Test
    public fun `a load runs in its first caller's context unless the cache was given a load context`(): Unit = runTest {
        val named: suspend (String) -> SculkResult<String?> = { SculkResult.success(currentCoroutineContext()[CoroutineName]?.name) }
        val settings = CacheSettings(maximumSize = 10)
        val inCaller = create<String, String>(owner, settings, clock, null)
        val inGiven = create<String, String>(owner, settings, clock, CoroutineName("loads"))
        withContext(CoroutineName("caller")) {
            assertEquals(SculkResult.success("caller"), inCaller.get("a", named))
            assertEquals(SculkResult.success("loads"), inGiven.get("a", named))
        }
    }

    @Test
    public fun `a value expires once its time after writing has passed`(): Unit = runTest {
        val cache = cache()
        cache.get("a", loading(value(1)))
        pass(10.seconds - 1.milliseconds)
        assertEquals(CacheLookup.Present(1), cache.getIfPresent("a"))
        pass(1.milliseconds)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertEquals(value(2), cache.get("a", loading(value(2))))
    }

    @Test
    public fun `reading a value keeps it alive under expire after access, and an idle value expires`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 100, expireAfterAccess = 10.seconds))
        cache.put("a", 1)
        repeat(3) {
            pass(6.seconds)
            assertEquals(CacheLookup.Present(1), cache.getIfPresent("a"))
        }
        pass(10.seconds)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
    }

    @Test
    public fun `a value read often still expires when its time after writing passes`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 100, expireAfterWrite = 10.seconds, expireAfterAccess = 4.seconds))
        cache.put("a", 1)
        repeat(3) {
            pass(3.seconds)
            assertEquals(CacheLookup.Present(1), cache.getIfPresent("a"))
        }
        pass(1.seconds)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
    }

    @Test
    public fun `an absence is remembered for its own time, is not extended by reads, and then loads again`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 100, expireAfterAccess = 1.hours, absentFor = 5.seconds))
        assertEquals(value(null), cache.get("a", loading(value(null))))
        pass(4.seconds)
        assertEquals(CacheLookup.Absent, cache.getIfPresent("a"))
        assertEquals(value(null), cache.get("a", loading(value(1))))
        assertEquals(1, loads)
        pass(1.seconds)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertEquals(value(1), cache.get("a", loading(value(1))))
        assertEquals(2, loads)
    }

    @Test
    public fun `without an absence time a load that finds nothing runs again on every miss`(): Unit = runTest {
        val cache = cache()
        repeat(2) { assertEquals(value(null), cache.get("a", loading(value(null)))) }
        assertEquals(2, loads)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
    }

    @Test
    public fun `invalidating a key forgets only that key`(): Unit = runTest {
        val cache = cache()
        cache.put("a", 1)
        cache.put("b", 2)
        cache.invalidate("a")
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertEquals(CacheLookup.Present(2), cache.getIfPresent("b"))
    }

    @Test
    public fun `invalidating every key empties the cache`(): Unit = runTest {
        val cache = cache()
        ('a'..'e').forEach { cache.put(it.toString(), it.code) }
        cache.invalidateAll()
        assertEquals(0, cache.estimatedSize())
        assertEquals(CacheLookup.Missing, cache.getIfPresent("c"))
    }

    @Test
    public fun `invalidating by predicate forgets exactly the matching keys`(): Unit = runTest {
        val cache = cache()
        listOf("player:1", "player:2", "guild:1").forEach { cache.put(it, it.length) }
        cache.invalidateIf { it.startsWith("player:") }
        assertEquals(CacheLookup.Missing, cache.getIfPresent("player:1"))
        assertEquals(CacheLookup.Missing, cache.getIfPresent("player:2"))
        assertEquals(CacheLookup.Present(7), cache.getIfPresent("guild:1"))
    }

    @Test
    public fun `an invalidation during a load keeps its result out of the cache while its callers still receive it`(): Unit = runTest {
        val cache = cache()
        val invalidations: List<(Cache<String, Int>) -> Unit> =
            listOf({ it.invalidate("a") }, { it.invalidateAll() }, { it.invalidateIf { true } })
        for (invalidate in invalidations) {
            val gate = CompletableDeferred<Unit>()
            val caller = async { cache.get("a", loading(value(1)) { gate.await() }) }
            runCurrent()
            invalidate(cache)
            gate.complete(Unit)
            assertEquals(value(1), caller.await())
            assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        }
    }

    @Test
    public fun `a put during a load wins over the load's result`(): Unit = runTest {
        val cache = cache()
        val gate = CompletableDeferred<Unit>()
        val caller = async { cache.get("a", loading(value(1)) { gate.await() }) }
        runCurrent()
        cache.put("a", 2)
        gate.complete(Unit)
        assertEquals(value(1), caller.await())
        assertEquals(CacheLookup.Present(2), cache.getIfPresent("a"))
    }

    @Test
    public fun `the cache never holds more entries than its maximum size`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 10))
        repeat(100) { cache.put("key-$it", it) }
        assertTrue(cache.estimatedSize() <= 10, "holds ${cache.estimatedSize()} entries")
    }

    @Test
    public fun `closing the cache's scope cancels its loads, empties it and answers waiting and later gets with Closed`(): Unit = runTest {
        val owner = SculkScope.root("closing", FakeExecutor()) { throw it }
        val cache = create<String, Int>(owner, CacheSettings(maximumSize = 10), clock, null)
        cache.put("b", 2)
        var cancelled = false
        val endless = loading(value(1)) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val caller = async { cache.get("a", endless) }
        runCurrent()
        owner.close()
        runCurrent()
        assertTrue(cancelled)
        assertInstanceOf(SculkFailure.Closed::class.java, caller.await())
        assertEquals(CacheLookup.Missing, cache.getIfPresent("b"))
        assertInstanceOf(SculkFailure.Closed::class.java, cache.get("a", loading(value(1))))
        cache.put("b", 2)
        assertEquals(CacheLookup.Missing, cache.getIfPresent("b"))
    }

    @Test
    public fun `getAll loads every missing key in one call and leaves out keys with no value`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 100, absentFor = 10.seconds))
        cache.put("a", 1)
        val asked = mutableListOf<Set<String>>()

        val values = cache.getAll(listOf("a", "b", "c", "d")) { keys ->
            asked += keys
            SculkResult.success(mapOf("b" to 2, "c" to null, "z" to 26))
        }

        assertEquals(SculkResult.success(mapOf("a" to 1, "b" to 2)), values)
        assertEquals(listOf(setOf("b", "c", "d")), asked)
        assertEquals(CacheLookup.Present(2), cache.getIfPresent("b"))
        assertEquals(CacheLookup.Absent, cache.getIfPresent("c"))
        assertEquals(CacheLookup.Absent, cache.getIfPresent("d"))
        assertEquals(CacheLookup.Missing, cache.getIfPresent("z"))
    }

    @Test
    public fun `getAll joins a load already running for a key instead of asking for it again`(): Unit = runTest {
        val cache = cache()
        val gate = CompletableDeferred<Unit>()
        val single = async { cache.get("a", loading(value(1)) { gate.await() }) }
        runCurrent()
        val asked = mutableListOf<Set<String>>()

        val all = async { cache.getAll(listOf("a", "b")) { keys -> SculkResult.success(keys.associateWith { 9 }).also { asked += keys } } }
        runCurrent()
        gate.complete(Unit)

        assertEquals(SculkResult.success(mapOf("a" to 1, "b" to 9)), all.await())
        assertEquals(value(1), single.await())
        assertEquals(listOf(setOf("b")), asked)
    }

    @Test
    public fun `a get joining a key of a getAll load receives that load's value`(): Unit = runTest {
        val cache = cache()
        val gate = CompletableDeferred<Unit>()
        val all = async {
            cache.getAll(listOf("a", "b")) { keys ->
                gate.await()
                SculkResult.success(keys.associateWith { it.length })
            }
        }
        runCurrent()
        val single = async { cache.get("b", loading(value(5))) }
        runCurrent()
        gate.complete(Unit)

        assertEquals(value(1), single.await())
        assertEquals(SculkResult.success(mapOf("a" to 1, "b" to 1)), all.await())
        assertEquals(0, loads)
    }

    @Test
    public fun `a failed getAll load is returned and caches nothing`(): Unit = runTest {
        val cache = cache()
        val failure = SculkFailure.InvalidInput("profiles", "stored profiles", "a corrupt row")

        assertSame(failure, cache.getAll(listOf("a", "b")) { failure })
        assertEquals(CacheLookup.Missing, cache.getIfPresent("a"))
        assertEquals(SculkResult.success(emptyMap<String, Int>()), cache.getAll(emptyList()) { error("nothing to load") })
    }

    @Test
    public fun `a bound loader serves get and getAll`(): Unit = runTest {
        var loaded = 0
        val cache = cache().withLoader { key -> SculkResult.success(key.length.also { loaded++ }) }

        assertEquals(value(3), cache.get("abc"))
        assertEquals(SculkResult.success(mapOf("abc" to 3, "de" to 2)), cache.getAll(listOf("abc", "de")))
        assertEquals(2, loaded)
    }

    @Test
    public fun `a value older than refreshAfterWrite is returned at once and replaced by a reload in the background`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 100, expireAfterWrite = 1.hours, refreshAfterWrite = 1.seconds))
        assertEquals(value(1), cache.get("a", loading(value(1))))
        pass(2.seconds)
        val gate = CompletableDeferred<Unit>()

        assertEquals(value(1), cache.get("a", loading(value(2)) { gate.await() }))
        assertEquals(value(1), cache.get("a", loading(value(3))))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(CacheLookup.Present(2), cache.getIfPresent("a"))
        assertEquals(2, loads)
        assertEquals(1L, cache.stats().refreshes)
    }

    @Test
    public fun `getAll over stale values returns them at once and refreshes them in one batch`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 100, expireAfterWrite = 1.hours, refreshAfterWrite = 1.seconds))
        val asked = CopyOnWriteArrayList<Set<String>>()
        val old = mapOf("a" to 1, "b" to 2, "c" to 3)
        old.forEach(cache::put)
        pass(2.seconds)
        cache.put("fresh", 9)

        val answer = cache.getAll(old.keys + "fresh") { keys ->
            asked += keys
            SculkResult.success(keys.associateWith { 7 })
        }

        assertEquals(SculkResult.success(old + ("fresh" to 9)), answer)
        runCurrent()
        assertEquals(listOf(setOf("a", "b", "c")), asked.toList())
        assertEquals(CacheLookup.Present(7), cache.getIfPresent("b"))
        assertEquals(3L, cache.stats().refreshes)
    }

    @Test
    public fun `a refresh cancelled before dispatch can be claimed by a later batch`(): Unit = runTest {
        val dispatcher = AbandoningDispatcher(StandardTestDispatcher(testScheduler))
        val cache = create<String, Int>(owner, CacheSettings(10, refreshAfterWrite = 1.seconds), clock, dispatcher)
        cache.put("a", 1)
        pass(2.seconds)
        dispatcher.abandon = true
        cache.getAll(setOf("a")) { error("a cancelled refresh must not run") }
        runCurrent()
        dispatcher.abandon = false
        cache.getAll(setOf("a")) { SculkResult.success(mapOf("a" to 2)) }
        runCurrent()
        assertEquals(CacheLookup.Present(2), cache.getIfPresent("a"))
    }

    @Test
    public fun `a thrown batch refresh is reported once and later refreshes can replace or remove the stale values`(): Unit = runTest {
        val cache = cache(CacheSettings(10, refreshAfterWrite = 1.seconds))
        val old = mapOf("a" to 1, "b" to 2)
        old.forEach(cache::put)
        pass(2.seconds)
        val error = IllegalStateException("loader unavailable")
        assertEquals(SculkResult.success(old), cache.getAll(old.keys) { throw error })
        runCurrent()
        assertEquals(2L, cache.stats().loadFailures)
        val cause = (reported.single() as SculkFailureException).failure.cause
        assertEquals(error.message, assertInstanceOf(IllegalStateException::class.java, cause).message)
        reported.clear()
        assertEquals(SculkResult.success(old), cache.getAll(old.keys) { SculkResult.success(mapOf("a" to 3)) })
        runCurrent()
        assertEquals(CacheLookup.Present(3), cache.getIfPresent("a"))
        assertEquals(CacheLookup.Missing, cache.getIfPresent("b"))
    }

    @Test
    public fun `a batch refresh that fails keeps every value and is reported once`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 100, refreshAfterWrite = 1.seconds))
        val old = mapOf("a" to 1, "b" to 2)
        old.forEach(cache::put)
        pass(2.seconds)
        val failure = SculkFailure.InvalidInput("profiles", "stored profiles", "a corrupt table")

        assertEquals(SculkResult.success(old), cache.getAll(old.keys) { failure })
        runCurrent()

        assertEquals(CacheLookup.Present(1), cache.getIfPresent("a"))
        assertEquals(CacheLookup.Present(2), cache.getIfPresent("b"))
        assertEquals(listOf<SculkFailure>(failure), reported.map { (it as SculkFailureException).failure })
        reported.clear()
    }

    @Test
    public fun `a refresh that fails keeps the value it was replacing and reports the failure`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 100, refreshAfterWrite = 1.seconds))
        cache.put("a", 1)
        pass(2.seconds)
        val failure = SculkFailure.InvalidInput("profile", "a stored profile", "a corrupt row")

        assertEquals(value(1), cache.get("a", loading(failure)))
        runCurrent()

        assertEquals(CacheLookup.Present(1), cache.getIfPresent("a"))
        assertEquals(listOf<SculkFailure>(failure), reported.map { (it as SculkFailureException).failure })
        reported.clear()
    }

    @Test
    public fun `stats count hits, misses, loads and evictions`(): Unit = runTest {
        val cache = cache(CacheSettings(maximumSize = 2))
        cache.get("a", loading(value(1)))
        cache.get("a", loading(value(1)))
        cache.get("b", loading(SculkFailure.InvalidInput("profile", "a stored profile", "a corrupt row")))
        cache.put("b", 2)
        cache.put("c", 3)
        cache.getIfPresent("z")

        val stats = cache.stats()

        assertEquals(1L, stats.hits)
        assertEquals(3L, stats.misses)
        assertEquals(1L, stats.loadSuccesses)
        assertEquals(1L, stats.loadFailures)
        assertEquals(1L, stats.evictions)
        assertEquals(0.25, stats.hitRate)
    }

    /** Cancels the job of everything dispatched once [abandon] is set, as a platform refusing a task does. */
    private class AbandoningDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        @Volatile
        var abandon = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (abandon) context[Job]?.cancel()
            delegate.dispatch(context, block)
        }
    }
}
