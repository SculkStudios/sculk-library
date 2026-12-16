package studio.sculk.example.lobby

import studio.sculk.command.CommandSpec
import studio.sculk.command.command
import studio.sculk.command.paper.player
import studio.sculk.config.ConfigFile
import studio.sculk.getOrElse
import studio.sculk.leaderboard.LeaderboardPlaceholders
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.presentation.WarmupResult
import studio.sculk.text.Text

/**
 * The lobby's commands, built from its parts and nothing from the server, so `/coins` runs in unit
 * tests through `CommandDispatcher` exactly as on Paper. [coins] and [top], the coins board's placeholders,
 * are functions because they exist only once the database is open, after the commands are registered.
 */
class LobbyCommands(
    private val coins: () -> Coins,
    private val top: () -> LeaderboardPlaceholders,
    private val placeholders: PlaceholderRegistry,
    private val spawn: SpawnTeleport,
    private val settings: ConfigFile<LobbySettings>,
) {
    val coinsCommand: CommandSpec = command("coins") {
        description = "Show your coins and the richest players"
        executes {
            val id = source.uniqueId ?: fail("<danger>Only players have coins; try /coins top.")
            val balance = coins().balance(id).getOrElse { fail("<danger>Your coins could not be read. Try again in a moment.") }
            reply("<primary>You have <value><coins></value> coins.", "coins" to balance)
        }
        literal("top") {
            executes {
                val filled = coins().board.snapshot.entries.size
                if (filled == 0) fail("<muted>Nobody has coins yet. Vote for the server to be the first!")
                // Each line is a template of the board's position tags, rendered with the registry like any HUD line.
                top().lines("<muted><rank>.</muted> <name> <value><score></value>").take(filled).forEach { line ->
                    reply(Text.DEFAULT.render(line, placeholders.resolver()))
                }
            }
        }
    }

    val spawnCommand: CommandSpec = command("spawn") {
        description = "Go to spawn after a short warmup"
        player {
            val result = spawn.travel(player)
            if (result is WarmupResult.Cancelled) fail("<danger>Teleport cancelled: <cause>.", "cause" to result.cause.description)
        }
    }

    val lobbyCommand: CommandSpec = command("lobby") {
        description = "Manage the lobby"
        permission = "lobby.admin"
        literal("reload") {
            executes {
                // Reads the file off the tick thread, then runs the change listeners back on the sender's thread.
                settings.reloadOffThread().getOrElse { failure ->
                    fail("<danger>The config was not reloaded: <reason>", "reason" to failure.describe())
                }
                reply("<success>Reloaded the lobby config.")
            }
        }
    }

    val all: List<CommandSpec> get() = listOf(coinsCommand, spawnCommand, lobbyCommand)
}
