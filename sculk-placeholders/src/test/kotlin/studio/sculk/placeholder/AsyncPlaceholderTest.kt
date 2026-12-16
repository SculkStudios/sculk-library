package studio.sculk.placeholder

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.getOrNull
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.assertClean
import studio.sculk.text.Text
import kotlin.time.Duration.Companion.seconds

@OptIn(SculkExperimental::class)
class AsyncPlaceholderTest {
    private val clock = FakeClock()
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val placeholders = PlaceholderRegistry(scope, clock)
    private val text = Text.DEFAULT
    private val steve = Viewer("Steve")

    private var stored = 100
    private var loads = 0

    private fun balance(refresh: Refresh = Refresh.Every(10.seconds)) = placeholders.audienceAsync("shop:balance", refresh, initial = -1) {
        loads++
        stored
    }

    @Test
    fun `a render never waits for a load and shows the initial value until the first one arrives`() {
        balance()
        assertEquals("-1", text.render("<shop_balance>", placeholders.resolver(steve)).plain())
        assertEquals(0, loads, "nothing has loaded until the async context runs")
        executor.tick()
        assertEquals(1, loads)
        assertEquals("100", text.render("<shop_balance>", placeholders.resolver(steve)).plain())
    }

    @Test
    fun `a list of arguments changed after the read does not move the value to the changed ones`() {
        val stat = PlaceholderArgument.text("stat")
        val top = placeholders.globalAsync("stats:top", Refresh.UntilInvalidated, initial = "loading", arguments = listOf(stat)) {
            "best at ${this[stat]}"
        }
        val reused = mutableListOf("kills")
        top.value(reused)
        reused[0] = "deaths"
        executor.tick()
        assertEquals("best at kills", top.value(listOf("kills")).getOrNull())
        assertEquals("loading", top.value(listOf("deaths")).getOrNull(), "nothing has loaded for deaths yet")
        executor.tick()
        assertEquals("best at deaths", top.value(listOf("deaths")).getOrNull())
    }

    @Test
    fun `a load runs in the async context, never on the rendering thread`() {
        val contexts = mutableListOf<Boolean>()
        val motd = placeholders.globalAsync("server:motd", Refresh.UntilInvalidated) {
            contexts += executor.owns(ExecutionContext.Async)
            "hello"
        }
        motd.value()
        executor.tick()
        assertEquals(listOf(true), contexts)
        assertEquals("hello", motd.value().getOrNull())
    }

    @Test
    fun `a render on a thread that already counts as Async still never runs the load itself`() {
        var scheduled = 0
        // As on Paper, where every thread that is not a tick thread owns Async: another plugin's pool, say.
        val offTick = object : SculkExecutor by executor {
            override fun owns(context: ExecutionContext): Boolean = context == ExecutionContext.Async || executor.owns(context)

            override fun schedule(context: ExecutionContext, delayTicks: Int, work: SculkExecutor.Work): SculkHandle {
                scheduled++
                return executor.schedule(context, delayTicks, work)
            }
        }
        val placeholders = PlaceholderRegistry(SculkScope.root("plugin", offTick) { failures += it }, clock)
        val motd = placeholders.globalAsync("server:motd", Refresh.UntilInvalidated, initial = "loading") {
            loads++
            "hello"
        }
        assertEquals("loading", motd.value().getOrNull())
        assertEquals(0, loads)
        executor.tick()
        assertEquals("hello", motd.value().getOrNull())
        assertEquals(1, loads)
        assertEquals(1, scheduled, "one dispatch for the load and none for a warm read")
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `a load the executor refuses is dropped, and the next render asks again`() {
        var refusing = true
        val closing = object : SculkExecutor by executor {
            override fun schedule(context: ExecutionContext, delayTicks: Int, work: SculkExecutor.Work): SculkHandle {
                check(!refusing) { "plugin disabled" }
                return executor.schedule(context, delayTicks, work)
            }
        }
        val placeholders = PlaceholderRegistry(SculkScope.root("plugin", closing) { failures += it }, clock)
        val motd = placeholders.globalAsync("server:motd", Refresh.UntilInvalidated, initial = "loading") { "hello" }
        assertEquals("loading", motd.value().getOrNull())
        refusing = false
        motd.value()
        executor.tick()
        assertEquals("hello", motd.value().getOrNull())
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `an invalidation during a load counts even when a small cache evicts the player meanwhile`() {
        val placeholders = PlaceholderRegistry(scope, clock, cacheSize = 1)
        val balance = placeholders.audienceAsync("shop:balance", Refresh.UntilInvalidated, initial = -1) {
            stored.also { if (uniqueId == steve.uniqueId) delayTicks(3) }
        }
        balance.value(steve)
        executor.tick()
        stored = 5
        balance.invalidate(steve)
        balance.value(Viewer("Alex"))
        executor.tick(4)
        assertEquals(100, balance.value(steve).getOrNull(), "the load had read the old balance")
        executor.tick(5)
        assertEquals(5, balance.value(steve).getOrNull())
    }

    @Test
    fun `a stale value stays shown while a newer one loads`() {
        val balance = balance()
        balance.value(steve)
        executor.tick()
        stored = 250
        clock.advance(10.seconds)
        assertEquals(100, balance.value(steve).getOrNull(), "the stale value is shown while the reload runs")
        executor.tick()
        assertEquals(250, balance.value(steve).getOrNull())
        assertEquals(2, loads)
    }

    @Test
    fun `only one load runs per value at a time`() {
        val balance = balance(Refresh.Live)
        repeat(5) { balance.value(steve) }
        executor.tick()
        assertEquals(1, loads)
        repeat(5) { balance.value(steve) }
        executor.tick()
        assertEquals(2, loads, "a live async value reloads on the next render after each load")
    }

    @Test
    fun `invalidating starts a reload on the next render and keeps the old value shown meanwhile`() {
        val balance = balance(Refresh.UntilInvalidated)
        balance.value(steve)
        executor.tick()
        stored = 5
        balance.invalidate(steve)
        assertEquals(100, balance.value(steve).getOrNull())
        executor.tick()
        assertEquals(5, balance.value(steve).getOrNull())
    }

    @Test
    fun `a load requested before an invalidation is followed by another`() {
        val balance = balance(Refresh.UntilInvalidated)
        balance.value(steve)
        balance.invalidate(steve)
        executor.tick()
        assertEquals(100, balance.value(steve).getOrNull())
        executor.tick()
        assertEquals(2, loads, "the first result may predate the invalidation, so it does not count as fresh")
        balance.value(steve)
        executor.tick()
        assertEquals(2, loads)
    }

    @Test
    fun `a failed load is reported, keeps the last value, and waits before trying again`() {
        var fail = false
        val balance = placeholders.audienceAsync("shop:balance", Refresh.Live, initial = 0) {
            loads++
            if (fail) error("database down") else stored
        }
        balance.value(steve)
        executor.tick()
        fail = true
        balance.value(steve)
        executor.tick()
        val reported = failures.single()
        assertTrue(reported.message.orEmpty().startsWith("Placeholder <shop_balance> is unavailable: "), reported.message)
        assertEquals("database down", reported.cause?.message)
        assertEquals(100, balance.value(steve).getOrNull())
        executor.tick()
        assertEquals(2, loads, "no retry inside the back-off")
        clock.advance(5.seconds)
        fail = false
        stored = 7
        balance.value(steve)
        executor.tick()
        assertEquals(7, balance.value(steve).getOrNull())
    }

    @Test
    fun `nothing loads once the scope has closed`() {
        val balance = balance()
        scope.close()
        assertEquals(-1, balance.value(steve).getOrNull())
        assertEquals(0, executor.pendingCount)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `a load still queued when its placeholder closes never starts, and leaves the next one under that key alone`() {
        val closed = balance()
        closed.value(steve)
        closed.close()
        val next = placeholders.audienceAsync("shop:balance", Refresh.UntilInvalidated, initial = 0) { 7 }
        next.value(steve)
        executor.tick()
        assertEquals(0, loads)
        assertEquals(7, next.value(steve).getOrNull())
        assertEquals(0, executor.pendingCount)
    }

    @Test
    fun `a load still running when its placeholder closes is cancelled and reports no outage`() {
        val answer = CompletableDeferred<Int>()
        var ended: Throwable? = null
        val closed = placeholders.audienceAsync("shop:balance", Refresh.UntilInvalidated, initial = 0) {
            try {
                answer.await()
            } catch (failure: Throwable) {
                ended = failure
                error("the pool is closed")
            }
        }
        closed.value(steve)
        executor.tick()
        closed.close()
        executor.tick()
        assertInstanceOf(CancellationException::class.java, ended)
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `a load still queued when the plugin closes is no leak`() {
        val runtime = FakeRuntime().also { it.start() }
        PlaceholderRegistry(runtime.scope, clock).globalAsync("server:motd", Refresh.UntilInvalidated) { "hello" }.value()
        runtime.assertClean()
    }
}
