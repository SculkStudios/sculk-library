package studio.sculk.placeholder

import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.getOrNull
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

@OptIn(SculkExperimental::class)
class ChangeSignalTest {
    private val clock = FakeClock()
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val placeholders = PlaceholderRegistry(scope, clock)
    private val changes = mutableListOf<PlaceholderChange>()
    private val steve = Viewer("Steve")
    private val alex = Viewer("Alex")

    init {
        placeholders.onChange { changes += it }
    }

    @Test
    fun `an invalidation signals the audience, the pair or everyone it names`() {
        val balance = placeholders.audience("shop:balance", Refresh.UntilInvalidated) { 1 }
        val colour = placeholders.relational("teams:colour") { "red" }
        balance.invalidate(steve)
        colour.invalidate(steve, alex)
        balance.invalidate()
        val expected = listOf(
            PlaceholderChange.Audience(balance.key, steve.uniqueId),
            PlaceholderChange.Relation(colour.key, steve.uniqueId, alex.uniqueId),
            PlaceholderChange.Everyone(balance.key),
        )
        assertEquals(expected, changes)
    }

    @Test
    fun `an audience without a uuid pointer is signalled as everyone`() {
        val balance = placeholders.audience("shop:balance") { 1 }
        balance.invalidate(Console())
        assertEquals(listOf(PlaceholderChange.Everyone(balance.key)), changes)
    }

    @Test
    fun `an async load that delivers a different value signals a change, and an equal one does not`() {
        var stored = 1
        val balance = placeholders.audienceAsync("shop:balance", Refresh.Every(1.seconds)) { stored }
        balance.value(steve)
        executor.tick()
        assertEquals(listOf(PlaceholderChange.Audience(balance.key, steve.uniqueId)), changes, "the first value replaces the initial one")
        clock.advance(1.seconds)
        balance.value(steve)
        executor.tick()
        assertEquals(1, changes.size, "an equal value is no change")
        stored = 2
        clock.advance(1.seconds)
        balance.value(steve)
        executor.tick()
        assertEquals(2, changes.size)
    }

    @Test
    fun `a synchronous value recomputed after its interval signals when it differs`() {
        var stored = 1
        val balance = placeholders.audience("shop:balance", Refresh.Every(1.seconds)) { stored }
        balance.value(steve)
        assertEquals(emptyList<PlaceholderChange>(), changes, "the first value was shown by the render that computed it")
        stored = 2
        clock.advance(1.seconds)
        balance.value(steve)
        assertEquals(listOf(PlaceholderChange.Audience(balance.key, steve.uniqueId)), changes)
    }

    @Test
    fun `a synchronous recompute after an invalidation is not signalled twice`() {
        var stored = 1
        val balance = placeholders.audience("shop:balance", Refresh.UntilInvalidated) { stored }
        balance.value(steve)
        stored = 2
        balance.invalidate(steve)
        assertEquals(2, balance.value(steve).getOrNull())
        assertEquals(1, changes.size)
    }

    @Test
    fun `a listener that throws is reported and the others still run`() {
        val seen = mutableListOf<PlaceholderChange>()
        placeholders.onChange { error("broken listener") }
        placeholders.onChange { seen += it }
        placeholders.global("server:online") { 1 }.invalidate()
        assertEquals(1, seen.size)
        assertEquals("broken listener", failures.single().message)
    }

    @Test
    fun `closing a listener's handle stops it`() {
        val seen = mutableListOf<PlaceholderChange>()
        val handle = placeholders.onChange { seen += it }
        val online = placeholders.global("server:online") { 1 }
        online.invalidate()
        handle.close()
        online.invalidate()
        assertEquals(1, seen.size)
    }

    @Test
    fun `a dependent placeholder is invalidated with its source, narrowed to the same audience`() {
        var rank = "member"
        var computed = 0
        val rankOf = placeholders.audience("perms:rank", Refresh.UntilInvalidated) { rank }
        val colour = placeholders.audience("chat:colour", Refresh.UntilInvalidated) {
            computed++
            if (rankOf.value(audience).getOrNull() == "admin") "red" else "grey"
        }
        colour.invalidateWith(rankOf)
        colour.value(steve)
        colour.value(alex)
        rank = "admin"
        rankOf.invalidate(steve)
        assertEquals("red", colour.value(steve).getOrNull())
        assertEquals("grey", colour.value(alex).getOrNull(), "alex's colour was kept")
        assertEquals(3, computed)
        assertEquals(PlaceholderChange.Audience(colour.key, steve.uniqueId), changes.last())
    }

    @Test
    fun `a global placeholder depending on an audience placeholder is invalidated for everyone`() {
        var computed = 0
        val balance = placeholders.audience("shop:balance", Refresh.UntilInvalidated) { 1 }
        val richest = placeholders.global("shop:richest", Refresh.UntilInvalidated) { ++computed }
        richest.invalidateWith(balance)
        richest.value()
        balance.invalidate(steve)
        assertEquals(2, richest.value().getOrNull())
    }

    @Test
    fun `linking placeholders in a cycle is a wiring bug`() {
        val a = placeholders.global("x:a") { 1 }
        val b = placeholders.global("x:b") { 2 }
        val c = placeholders.global("x:c") { 3 }
        b.invalidateWith(a)
        c.invalidateWith(b)
        assertThrows<IllegalArgumentException> { a.invalidateWith(c) }
        assertThrows<IllegalArgumentException> { a.invalidateWith(a) }
    }

    @Test
    fun `closing a source ends its links, so a new placeholder under its key invalidates nothing until it is linked`() {
        val source = placeholders.global("x:source") { 1 }
        val dependent = placeholders.global("x:dependent") { 2 }
        dependent.invalidateWith(source)
        source.close()
        val replacement = placeholders.global("x:source") { 3 }
        replacement.invalidate()
        assertEquals(listOf(PlaceholderChange.Everyone(replacement.key)), changes)
        changes.clear()
        // The old link is gone, so linking the other way round is no cycle and one change goes through once.
        replacement.invalidateWith(dependent)
        dependent.invalidate()
        assertEquals(listOf(PlaceholderChange.Everyone(dependent.key), PlaceholderChange.Everyone(replacement.key)), changes)
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `a closed placeholder is refused at either end of a link`() {
        val closed = placeholders.global("x:closed") { 1 }
        val open = placeholders.global("x:open") { 2 }
        closed.close()
        assertThrows<IllegalStateException> { open.invalidateWith(closed) }
        assertThrows<IllegalStateException> { closed.invalidateWith(open) }
    }

    @Test
    fun `links made from two threads at once never form a cycle`() {
        repeat(200) { round ->
            val a = placeholders.global("a:$round") { 1 }
            val b = placeholders.global("b:$round") { 2 }
            val start = CyclicBarrier(2)
            val refused = AtomicInteger()
            val linking = listOf(a to b, b to a).map { (dependent, source) ->
                thread {
                    start.await()
                    try {
                        dependent.invalidateWith(source)
                    } catch (_: IllegalArgumentException) {
                        refused.incrementAndGet()
                    }
                }
            }
            linking.forEach(Thread::join)
            assertEquals(1, refused.get(), "round $round")
        }
    }

    @Test
    fun `a closed change listener leaves nothing behind in the scope`() {
        val before = scope.resources.snapshot().resources
        repeat(1_000) { placeholders.onChange { }.close() }
        assertEquals(before, scope.resources.snapshot().resources)
    }

    @Test
    fun `closing the registry releases its open change listeners from the scope and refuses new ones`() {
        val before = scope.resources.snapshot().resources
        val registry = PlaceholderRegistry(scope, clock)
        repeat(10) { registry.onChange { } }
        registry.close()
        assertEquals(before, scope.resources.snapshot().resources)
        assertThrows<IllegalStateException> { registry.onChange { } }
    }

    @Test
    fun `closing a dependent ends its link`() {
        var computed = 0
        val source = placeholders.global("x:source") { 1 }
        val dependent = placeholders.global("x:dependent", Refresh.UntilInvalidated) { ++computed }
        dependent.invalidateWith(source)
        dependent.close()
        source.invalidate()
        assertEquals(listOf(PlaceholderChange.Everyone(source.key)), changes)
    }

    @Test
    fun `a value invalidated again while it reloads reaches a linked placeholder, even when that reload brings the old one`() {
        var ledger = 100
        var gate: CompletableDeferred<Unit>? = null
        val balance = placeholders.globalAsync("shop:balance", Refresh.UntilInvalidated, initial = 0) { ledger.also { gate?.await() } }
        val line = placeholders.global("shop:line", Refresh.UntilInvalidated) { balance.value().getOrNull() }
        line.invalidateWith(balance)
        balance.value()
        executor.tick()
        assertEquals(100, line.value().getOrNull())
        val paused = CompletableDeferred<Unit>().also { gate = it }
        balance.invalidate()
        line.value()
        executor.tick()
        ledger = 70
        balance.invalidate()
        assertEquals(100, line.value().getOrNull(), "the reload that read 100 still runs")
        gate = null
        paused.complete(Unit)
        repeat(4) {
            executor.tick()
            line.value()
        }
        assertEquals(70, line.value().getOrNull())
    }

    @Test
    fun `a value invalidated again while its reload fails is loaded again for a linked placeholder`() {
        var ledger = 100
        var gate: CompletableDeferred<Unit>? = null
        val balance = placeholders.globalAsync("shop:balance", Refresh.UntilInvalidated, initial = 0) {
            gate?.await()?.let { error("database down") }
            ledger
        }
        val line = placeholders.global("shop:line", Refresh.UntilInvalidated) { balance.value().getOrNull() }
        line.invalidateWith(balance)
        balance.value()
        executor.tick()
        val paused = CompletableDeferred<Unit>().also { gate = it }
        balance.invalidate()
        line.value()
        executor.tick()
        ledger = 70
        balance.invalidate()
        line.value()
        gate = null
        paused.complete(Unit)
        repeat(4) {
            executor.tick()
            line.value()
        }
        assertEquals(70, line.value().getOrNull())
    }

    @Test
    fun `a registry closing as its last placeholder and listener end by themselves still closes`() {
        repeat(3_000) { round ->
            val registry = PlaceholderRegistry(scope, clock)
            val last = registry.global("x:last") { 1 }
            val listener = registry.onChange { }
            val start = CyclicBarrier(3)
            val ending = listOf(last::close, listener::close).map { end ->
                CompletableFuture.runAsync {
                    start.await()
                    end()
                }
            }
            start.await()
            registry.close()
            ending.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals(emptyList<SculkPlaceholder<*>>(), registry.registered, "round $round")
        }
    }
}
