package studio.sculk.connection.velocity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeRuntime

/** Every event the proxy holds for a handler is let go once, and refused first when no handler answered it. */
class HeldEventsTest {
    private val runtime = FakeRuntime(platform = FakeRuntime.velocity()).apply { start() }
    private val scope = runtime.scope.child("connections")
    private val happened = mutableListOf<String>()

    private fun hold(handler: suspend () -> Unit = { happened += "handled" }) =
        scope.hold({ happened += "refused" }, { happened += "released" }, handler)

    @Test
    fun `a handled event is released once, after its handler`() {
        hold()
        assertEquals(emptyList<String>(), happened)
        runtime.executor.tick()
        assertEquals(listOf("handled", "released"), happened)
    }

    @Test
    fun `an event held as the scope closes is refused and released once`() {
        hold()
        scope.close()
        runtime.executor.tick()
        assertEquals(listOf("refused", "released"), happened)
    }

    @Test
    fun `an event that arrives after the scope closed is refused and released at once`() {
        scope.close()
        hold()
        assertEquals(listOf("refused", "released"), happened)
    }

    @Test
    fun `a handler that throws still releases its event, without refusing what it decided`() {
        hold {
            happened += "handled"
            error("broken handler")
        }
        runtime.executor.tick()
        assertEquals(listOf("handled", "released"), happened)
    }
}
