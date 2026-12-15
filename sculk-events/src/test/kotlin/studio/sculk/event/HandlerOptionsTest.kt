@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
import kotlin.time.Duration.Companion.milliseconds

class HandlerOptionsTest {
    private class Move(val player: String, val changedBlock: Boolean = true)

    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) {}
    private val bus = LocalEventBus(scope) { _, failure -> throw AssertionError(failure) }

    private fun fire(vararg events: Move) = executor.run { events.forEach { bus.fire(it) } }

    @Test
    fun `a filtered handler sees only the events that pass`() {
        val seen = mutableListOf<String>()
        bus.listen<Move>(filter = { it.changedBlock }) { seen += it.player }
        fire(Move("Steve"), Move("Alex", changedBlock = false), Move("Kai"))
        assertEquals(listOf("Steve", "Kai"), seen)
    }

    @Test
    fun `a handler expiring after one call runs once`() {
        val seen = mutableListOf<String>()
        bus.listen<Move>(expiry = Expiry(calls = 1)) { seen += it.player }
        fire(Move("Steve"), Move("Alex"))
        assertEquals(listOf("Steve"), seen)
    }

    @Test
    fun `events the filter rejects do not count towards the call budget`() {
        val seen = mutableListOf<String>()
        bus.listen<Move>(filter = { it.player != "Alex" }, expiry = Expiry(calls = 2)) { seen += it.player }
        fire(Move("Alex"), Move("Steve"), Move("Alex"), Move("Kai"), Move("Zoe"))
        assertEquals(listOf("Steve", "Kai"), seen)
    }

    @Test
    fun `a handler stops at the first event that finds its condition false`() {
        var running = true
        val seen = mutableListOf<String>()
        bus.listen<Move>(expiry = Expiry(holds = { running })) { seen += it.player }
        fire(Move("Steve"))
        running = false
        fire(Move("Alex"))
        running = true
        fire(Move("Kai"))
        assertEquals(listOf("Steve"), seen, "an expired handler never comes back")
    }

    @Test
    fun `a handler expires once its duration has passed`() {
        val seen = mutableListOf<String>()
        // Wide enough that a slow CI runner never spends the whole life before the first event.
        bus.listen<Move>(expiry = Expiry(after = 300.milliseconds)) { seen += it.player }
        fire(Move("Steve"))
        Thread.sleep(600)
        fire(Move("Alex"))
        assertEquals(listOf("Steve"), seen)
    }

    @Test
    fun `an expiring observer starts once`() {
        val seen = mutableListOf<String>()
        bus.observe<Move>(expiry = Expiry(calls = 1)) { seen += it.player }
        fire(Move("Steve"), Move("Alex"))
        executor.tick(2)
        assertEquals(listOf("Steve"), seen)
    }

    @Test
    fun `closing an expiring handler early unregisters it`() {
        val seen = mutableListOf<String>()
        val handle = bus.listen<Move>(filter = { true }, expiry = Expiry(calls = 5)) { seen += it.player }
        fire(Move("Steve"))
        handle.close()
        fire(Move("Alex"))
        assertEquals(listOf("Steve"), seen)
    }

    @Test
    fun `an expiry that could never run the handler is refused`() {
        assertThrows<IllegalArgumentException> { Expiry(calls = 0) }
        assertThrows<IllegalArgumentException> { Expiry(after = (-1).milliseconds) }
    }
}
