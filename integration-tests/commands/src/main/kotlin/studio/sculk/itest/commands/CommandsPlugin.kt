package studio.sculk.itest.commands

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import org.bukkit.command.CommandException
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.Arguments
import studio.sculk.command.CommandDispatcher
import studio.sculk.command.CommandGate
import studio.sculk.command.CommandResult
import studio.sculk.command.CommandSource
import studio.sculk.command.CommandSpec
import studio.sculk.command.LabelCase
import studio.sculk.command.SenderKind
import studio.sculk.command.command
import studio.sculk.command.paper.commands
import studio.sculk.command.paper.playerProfiles
import studio.sculk.command.paper.world
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withGlobal
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.passIf
import studio.sculk.itest.harness.scenario
import studio.sculk.paper.Sculk
import studio.sculk.paper.SculkPaperPlugin
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration.Companion.hours

/**
 * Runs the same command specs through Paper's Brigadier tree and through Sculk's own interpreter in
 * one server, and checks that every input reaches the same executor with the same values. Writes
 * `results.properties` and stops the server.
 */
@OptIn(SculkExperimental::class)
class CommandsPlugin : SculkPaperPlugin() {
    internal val results = Scenarios(trace = true)
    private val recorded = ConcurrentLinkedQueue<String>()

    private val specs: List<CommandSpec> = listOf(
        command("itest-pay") {
            val target = word("player")
            val amount = double("amount", min = 0.01)
            executes { record("pay ${this[target]} ${this[amount]}") }
        },
        command("itest-heal") {
            val amount = integer("amount", min = 1, max = 20).optional(20)
            executes { record("heal ${this[amount]}") }
        },
        command("itest-eco", "itest-economy") {
            literal("give", "add") {
                val amount = long("amount", min = 1)
                executes { record("give ${this[amount]}") }
            }
            literal("reset") { executes { record("reset") } }
        },
        command("itest-mode") {
            val mode = choice("mode", mapOf("survival" to "S", "creative" to "C"))
            executes { record("mode ${this[mode]}") }
        },
        command("itest-note") {
            val title = string("title")
            val body = greedy("body")
            executes { record("note ${this[title]}|${this[body]}") }
        },
        command("itest-mute") {
            val length = duration("length", max = 30.hours)
            val flag = boolean("silent").optional(false)
            executes { record("mute ${this[length]} ${this[flag]}") }
        },
        command("itest-ids") {
            val id = uuid("id")
            val sound = key("sound")
            executes { record("ids ${this[id]} ${this[sound].asString()}") }
        },
        command("itest-code") {
            val code = word("code", maxLength = 4, pattern = Regex("[A-Z0-9]+"))
            executes { record("code ${this[code]}") }
        },
        command("itest-give") {
            val player = word("player")
            val silent = flag("silent", short = 's')
            val amount = flag("amount", Arguments.integer(1, 64), short = 'n')
            executes { record("give ${this[player]} silent=${this[silent]} amount=${this[amount]}") }
        },
        command("itest-context") {
            executes { record("global ${sculk.scope.execution.executor.owns(ExecutionContext.Global)}") }
        },
        command("itest-send") {
            val player = word("player").optional("self")
            val item = word("item")
            executes { record("send ${this[player]} ${this[item]}") }
        },
        command("itest-weather") {
            val weather = enum<Weather>("weather")
            executes { record("weather ${this[weather]}") }
        },
    )

    internal enum class Weather { CLEAR, RAIN }

    private val clientScenarios = ClientScenarios(this)

    private val permissionScenarios = PermissionScenarios(this)

    private val nativeOnly = command("itest-world") {
        val world = world("world")
        executes { record("world ${this[world].name}") }
    }

    private val profiles = command("itest-profiles") {
        val players = playerProfiles("players")
        executes {
            val global = sculk.scope.execution.executor.owns(ExecutionContext.Global)
            record("profiles ${this[players].map { it.name }} global=$global")
        }
    }

    // Declared before the tree is built and opened long after, as by a plugin whose start() waits on I/O first.
    private val startup = CommandGate()

    @Volatile
    private var gatedSites: Map<String, String>? = null

    private val gated = command("itest-gated") {
        val site = choice("site") { _ -> checkNotNull(gatedSites) { "The sites were read before the gate opened." } }
        executes { record("gated ${this[site]}") }
    }.gated(startup)

    /** Inputs both paths must agree on, valid and invalid. */
    private val inputs = listOf(
        "itest-pay Alex 12.5",
        "itest-pay Alex 0",
        "itest-pay Alex",
        "itest-heal",
        "itest-heal 7",
        "itest-heal 21",
        "itest-eco give 30",
        "itest-economy add 5",
        "ITEST-Eco give 30",
        "itest-eco GIVE 30",
        "itest-eco reset",
        "itest-eco take 5",
        "itest-mode CREATIVE",
        "itest-mode adventure",
        "itest-note \"shopping list\" eggs and milk",
        "itest-note plain body text here",
        "itest-mute 1h30m",
        "itest-mute 90s true",
        "itest-mute 31h",
        "itest-ids 123e4567-e89b-12d3-a456-426614174000 block.note_block.bell",
        "itest-ids not-a-uuid minecraft:stone",
        "itest-code AB12",
        "itest-code toolong",
        "itest-code ab",
        "itest-give Steve",
        "itest-give Steve --silent --amount 5",
        "itest-give Steve -s -n 7",
        "itest-give Steve --amount 99",
        "itest-give Steve --loud",
        "itest-send diamond",
        "itest-send Alex diamond",
        "itest-send",
        "itest-send Alex diamond extra",
        "itest-weather RAIN",
        "itest-weather clear",
        "itest-weather snow",
    )

    override suspend fun start() {
        val commands = sculk.commands()
        commands.register(*specs.toTypedArray())
        commands.register(nativeOnly, profiles)
        commands.register(gated)
        commands.register(*permissionScenarios.specs.toTypedArray())
        commands.register(*clientScenarios.specs.toTypedArray())
        permissionScenarios.register()
        sculk.scope.launch {
            delayTicks(20)
            results.scenario("late-registration-is-refused") {
                try {
                    commands.register(command("itest-late") { executes {} })
                    "FAIL: a command registered after the tree was built was accepted"
                } catch (_: IllegalStateException) {
                    "PASS"
                }
            }
            results.scenario("commands-first-asked-for-after-enabling-say-what-to-do") {
                // Never closed: a close also releases what this runtime shares with the plugin's own.
                val late = Sculk.attach(this@CommandsPlugin)
                val said = runCatching { late.commands() }.exceptionOrNull()?.message.orEmpty()
                passIf("before it first suspends" in said && "gated()" in said) { "commands() said '$said'" }
            }
            results.scenario("paper-and-interpreter-agree") { conformance(commands.labelCase) }
            results.scenario("native-world-argument") {
                val world = server.worlds.first()
                val outcome = runOnPaper("itest-world ${world.key.asString()}")
                passIf(outcome == "world ${world.name}") { "recorded '$outcome'" }
            }
            // Offline mode makes a name's profile without a lookup, so this checks the hop to Async and back, not Mojang.
            results.scenario("written-profile-names-resolve-off-thread-and-run-on-the-senders-thread") {
                val outcome = runOnPaper("itest-profiles Notch", ticks = 20)
                passIf(outcome == "profiles [Notch] global=true") { "recorded '$outcome'" }
            }
            results.scenario("console-commands-start-on-global") {
                val outcome = runOnPaper("itest-context")
                passIf(outcome == "global true") { "recorded '$outcome'" }
            }
            results.scenario("a-gated-command-runs-nothing-until-its-gate-opens-after-the-tree-is-built") {
                val closed = runOnPaper("itest-gated planet")
                gatedSites = mapOf("planet" to "https://planet.example")
                startup.open()
                val open = runOnPaper("itest-gated planet")
                passIf(closed == null && open == "gated https://planet.example") {
                    "recorded '$closed' while the gate was closed and '$open' once it opened"
                }
            }

            results.scenario("help-for-a-command-lists-its-forms-with-descriptions") {
                val topic = server.helpMap.getHelpTopic("/itest-kit")
                // The help map holds legacy text; its colour codes are not under test.
                val text = topic?.getFullText(server.consoleSender).orEmpty().replace(Regex("§."), "")
                passIf(topic != null && "/itest-kit list · List the kits" in text && "/itest-kit claim <kit> · Claim a kit" in text) {
                    "the help topic is ${topic?.javaClass?.simpleName} with '$text'"
                }
            }
            permissionScenarios.run()
            clientScenarios.run(commands)
            write()
            withGlobal { server.shutdown() }
        }
    }

    private suspend fun conformance(labelCase: LabelCase): String {
        val interpreter = CommandDispatcher(labelCase = labelCase).apply { specs.forEach(::register) }
        val mismatches = inputs.mapNotNull { input ->
            val paper = runOnPaper(input)
            val sculkOutcome = interpreter.execute(ConsoleSource, input)
            val interpreted = recorded.poll().also { recorded.clear() }
            val agree = paper == interpreted && (sculkOutcome == CommandResult.Success) == (interpreted != null)
            if (agree) null else "'$input': paper '$paper', interpreter '$interpreted' (${sculkOutcome::class.simpleName})"
        }
        return if (mismatches.isEmpty()) "PASS (${inputs.size} inputs)" else "FAIL: ${mismatches.joinToString("; ")}"
    }

    /**
     * Dispatches [input] as the console on the global region and returns what the executor recorded,
     * or null. Paper 26 throws syntax errors out of dispatchCommand where 1.21 only reports them to
     * the sender; both mean the executor did not run.
     */
    internal suspend fun runOnPaper(input: String, ticks: Int = 2): String? {
        recorded.clear()
        withGlobal {
            try {
                server.dispatchCommand(server.consoleSender, input)
            } catch (_: CommandException) {
                false
            }
        }
        withGlobal { delayTicks(ticks) }
        return recorded.poll().also { recorded.clear() }
    }

    internal fun record(outcome: String) {
        recorded += outcome
    }

    private fun write() = results.write(File(dataFolder, "results.properties"))

    /** The console as the interpreter sees it: every permission, messages discarded. */
    private object ConsoleSource : CommandSource {
        override val name: String = "Console"
        override val kind: SenderKind = SenderKind.CONSOLE
        override val uniqueId: UUID? = null
        override val audience: Audience = object : Audience {
            override fun sendMessage(message: Component) = Unit
        }
        override val executionContext: ExecutionContext = ExecutionContext.Global
        override val platformSender: Any = this

        override fun hasPermission(permission: String): Boolean = true
    }
}
