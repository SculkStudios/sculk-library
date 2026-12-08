package studio.sculk.itest.velocity

import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.permission.Tristate
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.command.CommandSpec
import studio.sculk.command.command
import studio.sculk.command.velocity.VelocityCommands
import studio.sculk.execution.delayTicks
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.passIf
import studio.sculk.itest.harness.scenario
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration.Companion.milliseconds

/** A source that holds every permission and keeps what it is told as plain text. */
internal class ListeningSource : CommandSource {
    val heard = ConcurrentLinkedQueue<String>()

    override fun getPermissionValue(permission: String): Tristate = Tristate.TRUE

    override fun sendMessage(message: Component) {
        heard += PlainTextComponentSerializer.plainText().serialize(message)
    }
}

/**
 * What a proxy sender sees of Sculk commands through Velocity's own dispatcher: completions and
 * tooltips from a suspending provider, refusals explained as they are typed, help pages, the
 * typed player body refusing other senders, and a registration handle that takes its command away.
 */
internal class ProxyCommandScenarios(private val plugin: VelocityThreadingPlugin) {
    val specs: List<CommandSpec> = listOf(
        command("vtest-warp") {
            val name = word("name").suggests {
                // Suspends off the proxy's network thread, as a provider reading storage would.
                delay(50.milliseconds)
                add("spawn", "<muted>The world spawn")
                add("shop")
            }
            executes { plugin.recorded += "warp ${this[name]}" }
        },
        command("vtest-kit") {
            description = "Kits"
            help(pageSize = 2)
            literal("list") {
                description = "List the kits"
                executes {}
            }
            literal("claim") {
                description = "Claim a kit"
                word("kit").also { executes {} }
            }
        },
        command("vtest-whoami") { player { reply("<value>", "value" to uniqueId.toString()) } },
    )

    suspend fun run(results: Scenarios, commands: VelocityCommands) {
        val manager = plugin.proxyServer.commandManager
        val console = plugin.proxyServer.consoleCommandSource
        results.scenario("commands-suspending-suggestions-carry-tooltips-through-the-proxy") {
            val offered = manager.offerBrigadierSuggestions(console, "vtest-warp s").await().list
                .associate { it.text to (it.tooltip?.string ?: "") }
            passIf(offered == mapOf("shop" to "", "spawn" to "The world spawn")) { "offered $offered" }
        }
        results.scenario("commands-a-refused-value-is-explained-while-it-is-typed") {
            val offered = manager.offerBrigadierSuggestions(console, "vtest-mute 5x").await().list
                .associate { it.text to (it.tooltip?.string ?: "") }
            passIf(offered["5x"]?.startsWith("Invalid <length>: expected a duration") == true) { "offered $offered" }
        }
        results.scenario("commands-help-pages-answer-the-sender") {
            val sender = ListeningSource()
            manager.executeAsync(sender, "vtest-kit help").await()
            delayTicks(4)
            val heard = sender.heard.toList()
            passIf(heard.take(2) == listOf("/vtest-kit · page 1 of 2", "/vtest-kit help [page] · Shows how to use this command")) {
                "heard $heard"
            }
        }
        results.scenario("commands-a-player-body-refuses-another-sender") {
            val sender = ListeningSource()
            manager.executeAsync(sender, "vtest-whoami").await()
            delayTicks(4)
            val heard = sender.heard.toList()
            passIf(heard.size == 1 && "player" in heard.single()) { "heard $heard" }
        }
        results.scenario("commands-a-registration-handle-removes-its-command") {
            val handle = commands.register(command("vtest-dynamic") { executes { plugin.recorded += "dynamic" } })
            val present = manager.hasCommand("vtest-dynamic")
            handle.close()
            passIf(present && !manager.hasCommand("vtest-dynamic")) { "present $present, after close ${manager.hasCommand("vtest-dynamic")}" }
        }
    }
}
