package studio.sculk.command

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeCommandSource
import java.io.IOException
import java.sql.SQLException

class ErrorHandlerTest {
    private val steve = FakeCommandSource("Steve")

    private val dispatcher = CommandDispatcher().apply {
        errors.on<IOException> { reply("<danger>Storage is offline.") }
        register(
            command("bank") {
                onError<SQLException> { error -> reply("<danger>The bank is closed: <reason>", "reason" to error.message) }
                literal("open") { executes { throw SQLException("maintenance") } }
                literal("save") { executes { throw IOException("disk") } }
                literal("crash") { executes { throw IllegalStateException("bug") } }
                literal("vault") {
                    onError<SQLException> { fail("<danger>The vault is sealed.") }
                    executes { throw SQLException("sealed") }
                }
                literal("broken") {
                    onError<SQLException> { error("handler bug") }
                    executes { throw SQLException("first") }
                }
            },
        )
    }

    @Test
    fun `a command's handler answers its exceptions, and the registry's answers the rest`() = runTest {
        val opened = dispatcher.execute(steve, "bank open")
        assertTrue(opened is CommandResult.Handled)
        assertTrue(dispatcher.execute(steve, "bank save") is CommandResult.Handled)
        assertEquals(listOf("The bank is closed: maintenance", "Storage is offline."), steve.plainMessages)
    }

    @Test
    fun `the nearest block's handler wins, and it may fail with its own message`() = runTest {
        assertTrue(dispatcher.execute(steve, "bank vault") is CommandResult.Failed)
        assertEquals(listOf("The vault is sealed."), steve.plainMessages)
    }

    @Test
    fun `an exception no handler takes, or a handler that throws, is still an error with the original cause`() = runTest {
        assertTrue(dispatcher.execute(steve, "bank crash") is CommandResult.Error)
        val broken = dispatcher.execute(steve, "bank broken") as CommandResult.Error
        assertEquals("first", broken.cause.message)
        assertEquals("handler bug", broken.cause.suppressed.single().message)
    }
}
