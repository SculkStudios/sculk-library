package studio.sculk.itest.commands

import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandSpec
import studio.sculk.command.command
import studio.sculk.command.paper.PaperCommands
import studio.sculk.command.paper.player
import studio.sculk.execution.ExecutionContext
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.harness.passIf
import studio.sculk.itest.harness.scenario
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What a real client sees of Sculk commands on this server: completions and their tooltips from a
 * suspending provider, literal choices the client checks itself, explained refusals as it types,
 * clickable help pages, corrections and error markers, the typed player body, and commands added
 * after startup.
 */
internal class ClientScenarios(private val plugin: CommandsPlugin) {
    val specs: List<CommandSpec> = listOf(
        command("itest-warp") {
            val name = word("name").suggests {
                // Suspends off the server thread, as a provider reading storage would.
                delay(50.milliseconds)
                add("spawn", "<muted>The world spawn")
                add("shop")
            }
            executes { plugin.record("warp ${this[name]}") }
        },
        command("itest-strict") {
            val mode = choice("mode", mapOf("survival" to 0, "creative" to 1), ignoreCase = false)
            executes { plugin.record("strict ${this[mode]}") }
        },
        command("itest-kit") {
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
        command("itest-whoami") { player { reply("<value>", "value" to player.name) } },
    )

    @OptIn(SculkExperimental::class)
    suspend fun run(commands: PaperCommands) {
        withContext(plugin.sculk.scope.execution.dispatcher(ExecutionContext.Async)) {
            BotDriver("SculkBot", plugin.server.port).use { bot ->
                bot.await("JOINED", 60)
                val tree = bot.await("TREE", 30) { event -> event.fields.any { it.startsWith("itest-strict") } }.fields
                plugin.results.scenario("a-suspending-provider-reaches-the-client-with-its-tooltips") {
                    val offered = bot.suggest("/itest-warp s")
                    passIf(offered == mapOf("shop" to "", "spawn" to "The world spawn")) { "offered $offered" }
                }
                plugin.results.scenario("a-case-sensitive-choice-reaches-the-client-as-literals-it-checks") {
                    val literals = tree.filter { it.startsWith("itest-strict ") }.toSet()
                    passIf(literals == setOf("itest-strict survival", "itest-strict creative")) { "the client's tree holds $literals" }
                }
                plugin.results.scenario("a-refused-value-is-explained-while-it-is-typed") {
                    val offered = bot.suggest("/itest-mute 5x")
                    passIf(offered["5x"]?.startsWith("Invalid <length>: expected a duration") == true) { "offered $offered" }
                }
                plugin.results.scenario("a-refused-value-is-marked-where-it-starts") {
                    bot.command("itest-code toolong")
                    // Vanilla appends its marker as the translatable command.context.here, which the client renders as <--[HERE].
                    val marker = bot.await("CHAT", 10) { "command.context.here" in it.fields.first() }.fields.first()
                    passIf(marker.endsWith("...test-code toolongcommand.context.here")) { "the client saw '$marker'" }
                }
                plugin.results.scenario("help-pages-reach-the-client") {
                    bot.command("itest-kit help")
                    val header = bot.await("CHAT", 10) { it.fields.first().startsWith("/itest-kit ·") }.fields.first()
                    val first = bot.await("CHAT", 10).fields.first()
                    passIf(header == "/itest-kit · page 1 of 2" && first == "/itest-kit help [page] · Shows how to use this command") {
                        "the client saw '$header' then '$first'"
                    }
                }
                plugin.results.scenario("a-misspelt-command-name-is-corrected") {
                    bot.command("itest-kti list")
                    val hint = bot.await("CHAT", 10) { "Did you mean" in it.fields.first() }.fields.first()
                    passIf("Did you mean /itest-kit list?" in hint) { "the client saw '$hint'" }
                }
                plugin.results.scenario("a-player-body-gets-the-player-without-a-cast") {
                    bot.command("itest-whoami")
                    val name = bot.await("CHAT", 10) { it.fields.first() == "SculkBot" }.fields.first()
                    passIf(name == "SculkBot") { "the client saw '$name'" }
                }
                plugin.results.scenario("a-command-added-at-run-time-reaches-the-client", timeout = 90.seconds) {
                    val dynamic = command("itest-dynamic") { executes { plugin.record("dynamic") } }
                    when (val added = commands.add(dynamic)) {
                        is SculkResult.Success -> {
                            bot.await("TREE", 60) { event -> "itest-dynamic" in event.fields }
                            val outcome = plugin.runOnPaper("itest-dynamic")
                            added.value.close()
                            bot.await("TREE", 60) { event -> event.fields.none { it == "itest-dynamic" } }
                            passIf(outcome == "dynamic") { "ran as '$outcome'" }
                        }

                        is SculkFailure.UnsupportedCapability -> "SKIP: this server refuses to reload data packs: ${added.reason}"

                        is SculkFailure -> "FAIL: ${added.describe()}"
                    }
                }
            }
        }
    }
}
