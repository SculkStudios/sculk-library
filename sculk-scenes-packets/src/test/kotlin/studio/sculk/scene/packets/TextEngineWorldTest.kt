package studio.sculk.scene.packets

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.WorldKey
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityValues
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.util.UUID

/** Two worlds may each hold an entity with the id of one display: only the display's own world draws its text. */
class TextEngineWorldTest {
    private val runtime = FakeRuntime().apply { start() }
    private val packets = FakePackets(runtime)
    private val steve = FakeEntity("Player Steve")
    private val overworld = UUID(0, 1)
    private val nether = UUID(0, 2)
    private val display = 42
    private val pairing = EntityMetadata(display, EntityValues.of { set(EntityField.SILENT, true) })
    private val queued = ArrayDeque<() -> Unit>()
    private var world = overworld
    private var inline = true
    private var online = true
    private var afterWorldRead: () -> Unit = {}
    private val engine = TextEngine(
        packets,
        { world.also { afterWorldRead() } },
        { _, never, work ->
            when {
                !online -> never()
                inline -> work()
                else -> queued += work
            }
        },
    ) { throw it }

    init {
        packets.join(steve, WorldKey("minecraft:overworld"))
    }

    @AfterEach
    fun close() {
        engine.close()
        runtime.close()
    }

    private fun textIn(packet: Any?): Component? = (packet as? EntityMetadata)?.values?.takeIf { it.has(EntityField.TEXT) }
        ?.value(EntityField.TEXT)

    @Test
    fun `an entity of another world with the display's id keeps its own metadata`() {
        val text = engine.attach(overworld, display) { Component.text("Hello") }
        world = nether
        assertEquals(pairing, packets.serverSends(steve.id, pairing))
        assertTrue(text.viewers.isEmpty())
        world = overworld
        assertEquals(Component.text("Hello"), textIn(packets.serverSends(steve.id, pairing)))
    }

    @Test
    fun `a text rendered after its viewer changed worlds is not sent`() {
        inline = false
        val text = engine.attach(overworld, display) { Component.text("Hello") }
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        world = nether
        queued.removeFirst()()
        assertTrue(packets.received(steve.id).isEmpty())
        assertTrue(text.viewers.isEmpty())
    }

    @Test
    fun `a new text waits for its viewer's thread, which sends only the newest and only in the display's world`() {
        val text = engine.attach(overworld, display) { Component.text("Hello") }
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        inline = false
        text.send(steve.id, Component.text("One"))
        text.send(steve.id, Component.text("Two"))
        assertTrue(packets.received(steve.id).isEmpty())
        queued.removeFirst()()
        assertTrue(queued.isEmpty())
        assertEquals(listOf(Component.text("Two")), packets.received(steve.id).map(::textIn))

        packets.clearReceived(steve.id)
        text.send(steve.id, Component.text("Three"))
        world = nether
        queued.removeFirst()()
        assertTrue(packets.received(steve.id).isEmpty())
    }

    @Test
    fun `a new text is not sent to a client that lost the display and got it again meanwhile`() {
        val text = engine.attach(overworld, display) { Component.text("Hello") }
        packets.serverSends(steve.id, pairing)
        inline = false
        text.send(steve.id, Component.text("Old news"))
        engine.left(steve.id)
        inline = true
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        queued.removeFirst()()
        assertTrue(packets.received(steve.id).isEmpty())
    }

    @Test
    fun `a viewer who left just as their text was asked for gets it when they come back`() {
        engine.attach(overworld, display) { Component.text("Hello") }
        afterWorldRead = {
            afterWorldRead = {}
            online = false
            engine.left(steve.id)
        }
        packets.serverSends(steve.id, pairing)
        online = true
        assertEquals(Component.text("Hello"), textIn(packets.serverSends(steve.id, pairing)))
    }

    @Test
    fun `a new text is not sent to a viewer who changed worlds, who gets it on coming back`() {
        var greeting = "Hello"
        val text = engine.attach(overworld, display) { Component.text(greeting) }
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        world = nether
        greeting = "Goodbye"
        text.send(steve.id, Component.text(greeting))
        assertTrue(packets.received(steve.id).isEmpty())
        world = overworld
        assertEquals(Component.text("Goodbye"), textIn(packets.serverSends(steve.id, pairing)))
    }

    @Test
    fun `a viewer who goes to another world and back is no viewer there and gets a text rendered anew`() {
        var greeting = "Hello"
        val text = engine.attach(overworld, display) { Component.text(greeting) }
        packets.serverSends(steve.id, pairing)
        engine.leftWorld(steve.id, nether)
        assertEquals(setOf(steve.id), text.viewers, "they were not in that world")
        engine.leftWorld(steve.id, overworld)
        assertTrue(text.viewers.isEmpty())
        greeting = "Welcome back"
        assertEquals(Component.text("Welcome back"), textIn(packets.serverSends(steve.id, pairing)))
    }
}
