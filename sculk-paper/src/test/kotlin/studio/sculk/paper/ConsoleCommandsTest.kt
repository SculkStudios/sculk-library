package studio.sculk.paper

import com.mojang.brigadier.LiteralMessage
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType
import org.bukkit.Server
import org.bukkit.command.CommandException
import org.bukkit.command.ConsoleCommandSender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import java.lang.reflect.Proxy

class ConsoleCommandsTest {
    private val console =
        Proxy.newProxyInstance(ConsoleCommandSender::class.java.classLoader, arrayOf(ConsoleCommandSender::class.java)) { _, _, _ -> null }
            as ConsoleCommandSender
    private val dispatched = mutableListOf<String>()

    private fun server(answer: (String) -> Boolean): Server =
        Proxy.newProxyInstance(Server::class.java.classLoader, arrayOf(Server::class.java)) { _, method, args ->
            when (method.name) {
                "getConsoleSender" -> console

                "dispatchCommand" -> {
                    val (sender, line) = requireNotNull(args)
                    assertSame(console, sender)
                    line as String
                    dispatched += line
                    answer(line)
                }

                else -> null
            }
        } as Server

    @Test
    fun `a command the server ran is a success, sent by the console`() {
        val result = dispatchAsConsole(server { true }, "time set day")
        assertEquals(SculkResult.ok(), result)
        assertEquals(listOf("time set day"), dispatched)
    }

    @Test
    fun `a command the server does not know is invalid input naming its label`() {
        val result = dispatchAsConsole(server { false }, "warpp spawn")
        assertTrue(result is SculkFailure.InvalidInput, result.toString())
        assertEquals("/warpp spawn: expected a command this server knows, found 'warpp'.", (result as SculkFailure).message)
    }

    @Test
    fun `a malformed command that Paper 26 throws for is invalid input, not an exception`() {
        val syntax = SimpleCommandExceptionType(LiteralMessage("Unknown or incomplete command")).create()
        val rejecting = server { throw CommandException("Unhandled exception executing 'give Steve'", syntax) }
        val result = dispatchAsConsole(rejecting, "give Steve")
        assertTrue(result is SculkFailure.InvalidInput, result.toString())
        assertEquals(
            "/give Steve: expected a complete, valid command, found Unknown or incomplete command.",
            (result as SculkFailure).message,
        )
    }

    @Test
    fun `a command that fails on its own is an operation failure carrying the cause`() {
        val broken = IllegalStateException("economy is offline")
        val result = dispatchAsConsole(server { throw CommandException("Unhandled exception executing 'pay'", broken) }, "pay Steve 5")
        assertTrue(result is SculkFailure.OperationFailed, result.toString())
        assertSame(broken, (result as SculkFailure.OperationFailed).cause.cause)
    }
}
