@file:OptIn(SculkExperimental::class)

package studio.sculk.command

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.testkit.FakeRuntime

class ScopedRegistrationTest {
    private val runtime = FakeRuntime()
    private val dispatcher = CommandDispatcher()
    private val steve = FakeCommandSource("Steve")

    private fun ping() = command("ping", "p") { executes { } }

    @Test
    fun `closing the handle removes the command and its aliases`() = runTest {
        val handle = dispatcher.register(ping(), runtime.scope)
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "p"))
        handle.close()
        assertTrue(dispatcher.execute(steve, "ping") is CommandResult.UnknownCommand)
        assertTrue(dispatcher.execute(steve, "p") is CommandResult.UnknownCommand)
    }

    @Test
    fun `closing the owning scope removes the command`() = runTest {
        val child = runtime.scope.child("feature")
        dispatcher.register(ping(), child)
        child.close()
        assertTrue(dispatcher.commands.isEmpty())
    }

    @Test
    fun `a taken alias adds none of the command's labels`() {
        dispatcher.register(command("pong", "p") { executes { } })
        assertThrows<IllegalStateException> { dispatcher.register(ping(), runtime.scope) }
        assertEquals(listOf("pong"), dispatcher.commands.map { it.name })
    }
}
