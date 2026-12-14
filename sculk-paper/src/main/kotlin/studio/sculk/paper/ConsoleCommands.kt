package studio.sculk.paper

import com.mojang.brigadier.exceptions.CommandSyntaxException
import org.bukkit.Server
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.withGlobal

/**
 * Runs [command] as the server console, on the global thread, from any context, and returns once it
 * has run. A leading `/` is ignored. Fails with [SculkFailure.InvalidInput] for blank input, a command
 * the server does not know and one it rejects as malformed, and with [SculkFailure.OperationFailed]
 * when the command throws; it never throws for any of them.
 *
 * Paper and Folia 26 reject a malformed vanilla command, such as `give Steve`, and the call fails.
 * Paper 1.21 only prints that error to the console, so there the call succeeds.
 *
 * ```kotlin
 * sculk.dispatch("give ${player.name} diamond 1").onFailure { logger.warning(it.describe()) }
 * ```
 */
@SculkExperimental
public suspend fun PaperRuntime.dispatch(command: String): SculkResult<Unit> {
    val line = command.trim().removePrefix("/").trim()
    if (line.isEmpty()) return SculkFailure.InvalidInput("a console command", "a command", "nothing")
    return withGlobal { dispatchAsConsole(plugin.server, line) }
}

/** Runs [line] as [server]'s console on the calling thread, which must be the global one. */
internal fun dispatchAsConsole(server: Server, line: String): SculkResult<Unit> {
    val known = try {
        server.dispatchCommand(server.consoleSender, line)
    } catch (rejected: Exception) {
        // Paper 26 wraps a malformed command's Brigadier error; any other cause is the command's own failure.
        val syntax = generateSequence<Throwable>(rejected) { it.cause }.filterIsInstance<CommandSyntaxException>().firstOrNull()
        return if (syntax != null) {
            SculkFailure.InvalidInput("/$line", "a complete, valid command", syntax.message ?: "a malformed command")
        } else {
            SculkFailure.OperationFailed("run /$line", rejected)
        }
    }
    if (known) return SculkResult.ok()
    return SculkFailure.InvalidInput("/$line", "a command this server knows", "'${line.substringBefore(' ')}'")
}
