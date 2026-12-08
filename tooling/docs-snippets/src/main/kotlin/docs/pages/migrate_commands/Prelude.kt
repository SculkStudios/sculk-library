package docs.pages.migrate_commands

import docs.given.unreachable
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import org.bukkit.Difficulty
import org.bukkit.entity.Player
import studio.sculk.command.Arguments
import studio.sculk.command.command
import studio.sculk.command.paper.commands
import studio.sculk.command.paper.onlinePlayer

internal val balances: MutableMap<UUID, Double> get() = unreachable()

internal interface Warps {
    fun names(): List<String>

    fun teleport(player: Player, name: String)
}

internal val warps: Warps get() = unreachable()
