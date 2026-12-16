@file:OptIn(SculkExperimental::class)

package studio.sculk.command

import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.testkit.CommandTester
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.text.Text
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

class CommandGateTest {
    private val steve = FakeCommandSource("Steve", permissions = setOf("vote.admin"))

    // What the commands use, built only once the plugin has started; reading it earlier is the bug the gate prevents.
    private var sites: Map<String, String>? = null
    private val loadedSites: Map<String, String> get() = checkNotNull(sites) { "The sites are read before they were loaded." }
    private val runs = AtomicInteger()

    private val vote = command("vote") {
        executes {
            runs.incrementAndGet()
            reply("Sites: <sites>", "sites" to loadedSites.keys.joinToString())
        }
        literal("site") {
            val site = choice("site") { _ -> loadedSites }
            executes { reply("Vote at <url>", "url" to this[site]) }
        }
        literal("top") {
            val page = integer("page", min = 1).optional(1).suggests { addAll(loadedSites.keys) }
            executes { reply("Page <page>", "page" to this[page]) }
        }
        literal("reset") {
            permission = "vote.admin"
            confirm(10.seconds)
            executes { runs.incrementAndGet() }
        }
    }

    @Test
    fun `a gate keeps its no-argument constructor and accepts a template lambda by reference`() {
        val constructor: ((CommandSource) -> String) -> CommandGate = ::CommandGate
        assertEquals("Steve", constructor { it.name }.reply(steve))
        assertEquals(CommandGate.STARTING, CommandGate::class.java.getConstructor().newInstance().reply(steve))
    }

    @Test
    fun `a component gate sends the exact reply for this sender without parsing it as a template`() = runTest {
        val prefix = Component.text("<red>Votes")
        val gate = CommandGate.component { source -> prefix.append(Component.text(source.name)) }
        val tester = CommandTester(vote.gated(gate))
        val result = tester.dispatcher.execute(steve, "vote") as CommandResult.Failed
        assertEquals(prefix.append(Component.text("Steve")), result.reason)
        assertEquals(0, runs.get())
    }

    @Test
    fun `a gated command answers the gate's reply and runs nothing until the gate opens`() = runTest {
        val gate = CommandGate()
        val tester = CommandTester(vote.gated(gate))

        tester.run(steve, "vote").fails("The plugin is still starting. Try again in a moment.")
        assertEquals(0, runs.get())

        sites = mapOf("planet" to "https://planet.example")
        gate.open()
        tester.run(steve, "vote").succeeds().replies("Sites: planet")
        assertEquals(1, runs.get())
    }

    @Test
    fun `the reply is the gate's own template for each sender, rendered with the registry's theme`() = runTest {
        val gate = CommandGate { source -> if (source.kind == SenderKind.CONSOLE) "<muted>Starting." else "<danger>Hold on: <bold>loading" }
        val tester = CommandTester(vote.gated(gate))
        val console = FakeCommandSource("CONSOLE", kind = SenderKind.CONSOLE)

        tester.run(steve, "vote").fails("Hold on: loading")
        tester.run(console, "vote").fails("Starting.")
        val reason = (tester.dispatcher.execute(steve, "vote") as CommandResult.Failed).reason
        assertEquals(Text.DEFAULT.render("<danger>Hold on: <bold>loading"), reason)
    }

    @Test
    fun `suggestions and dynamic choices offer nothing while the gate is closed, and their completions once it opens`() = runTest {
        val gate = CommandGate()
        val tester = CommandTester(vote.gated(gate))

        tester.suggest(steve, "vote site ").exactly()
        tester.suggest(steve, "vote top ").exactly()
        tester.suggest(steve, "vote ").contains("site", "top")

        sites = mapOf("planet" to "https://planet.example", "servers" to "https://servers.example")
        gate.open()
        tester.suggest(steve, "vote site ").exactly("planet", "servers")
        tester.suggest(steve, "vote top ").exactly("planet", "servers")
    }

    @Test
    fun `a dynamic choice takes any word while the gate is closed, so the sender reads the reply rather than a refusal`() = runTest {
        val gate = CommandGate()
        val tester = CommandTester(vote.gated(gate))

        tester.run(steve, "vote site nowhere").fails("The plugin is still starting. Try again in a moment.")

        sites = mapOf("planet" to "https://planet.example")
        gate.open()
        tester.run(steve, "vote site planet").succeeds().replies("Vote at https://planet.example")
        tester.run(steve, "vote site nowhere").endsAs(CommandResult.InvalidArgument::class)
    }

    @Test
    fun `a choice inside a flag waits for the gate like any other`() = runTest {
        val gate = CommandGate()
        var asked = 0
        val warp = command("warp") {
            val world = flag(
                "world",
                Arguments.choice {
                    asked++
                    mapOf("lobby" to 1)
                },
            )
            executes { reply("World <world>", "world" to this[world]) }
        }
        val tester = CommandTester(warp.gated(gate))

        tester.run(steve, "warp --world lobby").fails("The plugin is still starting. Try again in a moment.")
        tester.suggest(steve, "warp --world ").excludes("--world lobby")
        assertEquals(0, asked)
        gate.open()
        tester.suggest(steve, "warp --world ").exactly("--world lobby")
        tester.run(steve, "warp --world lobby").succeeds().replies("World 1")
    }

    @Test
    fun `a value read while the gate was closed is never handed to the body, even when the gate has opened since`() = runTest {
        val gate = CommandGate()
        val siteNode = vote.gated(gate).root.children.first { it.name == "site" }.children.single() as CommandNode.Argument<*>
        val executor = checkNotNull(siteNode.executor)
        assertTrue(executor.waitsForGate)

        gate.open()
        assertFalse(executor.waitsForGate)
        val context = CommandContext.of(
            steve,
            "vote site planet",
            "vote",
            mapOf(siteNode.handle to UnresolvedArgument),
            Text.DEFAULT,
            CommandMessages.DEFAULT,
            FakeClock(),
        )
        val result = executor.run(context)
        assertTrue(result is CommandResult.Failed, "Expected the gate's reply, but the run ended as $result.")
    }

    @Test
    fun `a sender the command's requirement refuses is refused as before, not told the plugin is starting`() = runTest {
        val tester = CommandTester(vote.gated(CommandGate()))

        tester.run(FakeCommandSource("Alex"), "vote reset").endsAs(CommandResult.UnknownCommand::class)
    }

    @Test
    fun `the gated copy keeps the tree, the help and the middleware of the command it wraps`() {
        val gated = vote.gated(CommandGate())

        assertEquals(vote.tree(), gated.tree())
        assertEquals(vote.usage(steve), gated.usage(steve))
        assertEquals(vote.aliases, gated.aliases)
        val reset = gated.root.children.first { it.name == "reset" }
        assertTrue(checkNotNull(reset.executor).middleware.any { it is Confirmation })
    }

    @Test
    fun `opening a gate once lets every command behind it run, and opening it again changes nothing`() = runTest {
        val gate = CommandGate()
        sites = emptyMap()
        val tester = CommandTester(vote.gated(gate), command("ping") { executes { reply("pong") } }.gated(gate))

        gate.open()
        gate.open()
        assertTrue(gate.isOpen)
        tester.run(steve, "ping").succeeds().replies("pong")
        tester.run(steve, "vote").succeeds()
    }
}
