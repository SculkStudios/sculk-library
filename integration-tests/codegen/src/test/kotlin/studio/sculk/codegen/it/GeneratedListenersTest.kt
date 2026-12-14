@file:OptIn(SculkExperimental::class)

package studio.sculk.codegen.it

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.EventPriority
import studio.sculk.event.LocalEventBus
import studio.sculk.event.listen
import studio.sculk.event.observe
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor

class GeneratedListenersTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) {}

    private fun run(calls: Calls, register: (LocalEventBus) -> Unit): List<String> {
        val bus = LocalEventBus(scope.child("bus")) { _, failure -> throw AssertionError(failure) }
        register(bus)
        executor.run { listOf("friend", "stranger").forEach { bus.fire(Greeting(it)) } }
        executor.tickUntil { calls.seen.any { it.startsWith("observe") } }
        return bus.handlers().map { "${it.event} ${it.kind} ${it.priority}" }.sorted()
    }

    @Test
    fun `generated listeners register the handlers the DSL would, with their priorities, and run in the same order`() {
        val generatedCalls = Calls()
        val generatedHandles = mutableListOf<Int>()
        val generatedHandlers = run(generatedCalls) { bus -> generatedHandles += generatedListeners(bus, GreetingListener(generatedCalls)).size }

        val writtenCalls = Calls()
        val writtenHandlers = run(writtenCalls) { bus ->
            bus.listen<Greeting>(EventPriority.HIGH) { event ->
                writtenCalls.seen += "listen ${event.name}"
                if (event.name == "stranger") event.isCancelled = true
            }
            bus.listen<Greeting>(EventPriority.LOW, includeCancelled = true) { writtenCalls.seen += "first ${it.name}" }
            bus.observe<Greeting> { writtenCalls.seen += "observe ${it.name}" }
        }

        assertEquals(listOf(3), generatedHandles)
        assertEquals(writtenHandlers, generatedHandlers)
        assertEquals(writtenCalls.seen, generatedCalls.seen)
        assertEquals(
            listOf("first friend", "listen friend", "observe friend", "first stranger", "listen stranger"),
            generatedCalls.seen,
            "the cancelled stranger is observed by no one",
        )
    }
}
