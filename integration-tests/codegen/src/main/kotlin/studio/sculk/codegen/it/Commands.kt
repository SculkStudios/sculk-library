package studio.sculk.codegen.it

import studio.sculk.codegen.Arg
import studio.sculk.codegen.Command
import studio.sculk.codegen.Cooldown
import studio.sculk.codegen.Executes
import studio.sculk.codegen.Flag
import studio.sculk.codegen.Greedy
import studio.sculk.codegen.Permission
import studio.sculk.codegen.Range
import studio.sculk.codegen.Subcommand
import studio.sculk.command.CommandContext
import studio.sculk.command.PlayerContext
import java.math.BigDecimal
import java.util.UUID
import kotlin.time.Duration

/** What each annotated function was called with, in order, so tests compare it with the DSL's executors. */
class Calls {
    val seen = mutableListOf<String>()
}

@Command("pay", aliases = ["send"], description = "Pays a player", help = true)
@Permission("economy.pay")
class PayCommand(private val calls: Calls) {
    @Executes
    fun pay(
        context: CommandContext,
        target: String,
        @Range(min = "0.01", max = "1000000") amount: BigDecimal,
        @Flag(short = "s", description = "Pays without telling them") silent: Boolean,
        @Flag note: String?,
    ) {
        calls.seen += "pay ${context.source.name} $target $amount $silent $note"
    }
}

@Command("kit", description = "Kits")
class KitCommand(private val calls: Calls) {
    @Executes
    fun list(context: CommandContext) {
        calls.seen += "list ${context.source.name}"
    }

    @Subcommand("give", aliases = ["g"], description = "Gives a kit")
    @Permission("kit.give")
    @Cooldown("5s", bypass = "kit.nocooldown")
    fun give(context: CommandContext, @Arg(description = "Which kit") kit: String, @Range(min = "1", max = "64") count: Int?) {
        calls.seen += "give ${context.source.name} $kit $count"
    }

    @Subcommand("give")
    fun giveToPlayer(context: PlayerContext, kit: String, @Range(min = "1", max = "64") count: Int?) {
        calls.seen += "give-player ${context.source.name} ${context.uniqueId} $kit $count"
    }

    @Subcommand("admin reset")
    @Permission("kit.admin")
    suspend fun reset(@Arg("player-id") id: UUID, @Greedy(maxLength = 64) reason: String) {
        calls.seen += "reset $id $reason"
    }
}

enum class Mode { CREATIVE, SURVIVAL }

@Command("mode")
object ModeCommand {
    val seen = mutableListOf<String>()

    @Executes
    fun set(mode: Mode, @Range(max = "1h") until: Duration?, @Range(min = "-5") level: Long?) {
        seen += "set $mode $until $level"
    }
}
