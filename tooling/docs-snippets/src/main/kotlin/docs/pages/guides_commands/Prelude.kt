package docs.pages.guides_commands

import docs.given.unreachable
import java.util.Locale
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.command.Arguments
import studio.sculk.command.CommandDispatcher
import studio.sculk.command.CommandGate
import studio.sculk.command.CommandMessages
import studio.sculk.command.CommandResult
import studio.sculk.command.CommandSpec
import studio.sculk.command.command
import studio.sculk.command.paper.PlayerLookup
import studio.sculk.command.paper.commands
import studio.sculk.command.paper.offlinePlayer
import studio.sculk.command.paper.onlinePlayer
import studio.sculk.command.paper.success
import studio.sculk.execution.withAsync
import studio.sculk.permission.PermissionGroup
import studio.sculk.testkit.CommandTester
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.text.Translations

internal val balances: MutableMap<String, Double> get() = unreachable()

/** Warp names and what each leads to. */
internal val warps: Map<String, String> get() = unreachable()

/** Commands read from a config. */
internal val fromConfig: List<CommandSpec> get() = unreachable()

internal val handles: MutableList<SculkHandle> get() = unreachable()

internal val pay: CommandSpec get() = unreachable()
internal val economy: CommandSpec get() = unreachable()
internal val balance: CommandSpec get() = unreachable()
internal val daily: CommandSpec get() = unreachable()
internal val warp: CommandSpec get() = unreachable()
internal val vote: CommandSpec get() = unreachable()
internal val voteAdmin: CommandSpec get() = unreachable()

/** What the vote commands read, built once the plugin has started. */
internal class VoteService(val sites: List<String>)

internal var votes: VoteService? = null

internal fun loadSites(): List<String> = unreachable()

/** The players the plugin has records of. */
internal val knownVoters: PlayerLookup get() = unreachable()

internal fun reset(player: Player): Unit = unreachable()

/** A command whose branches check ShopPermissions. */
internal val shop: CommandSpec get() = unreachable()

internal object ShopPermissions : PermissionGroup("shop") {
    val prices = permission("admin.prices", "Change prices")
    val stock = permission("admin.stock", "Change stock")
    val admin = permission("admin", "Every admin command", children = listOf(prices, stock))
}
