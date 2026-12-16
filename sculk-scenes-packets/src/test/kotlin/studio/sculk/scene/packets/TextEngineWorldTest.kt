package studio.sculk.scene.packets

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.execution.WorldKey
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityValues
import studio.sculk.scene.RenderedText
import studio.sculk.scene.ViewerText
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
    private val retired = ArrayDeque<() -> Unit>()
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

                else -> {
                    queued += work
                    retired += never
                }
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
    fun `a turn that fails before it sends anything holds up no later text`() {
        val texts = listOf(display, display + 1).map { id -> engine.attach(overworld, id) { Component.text("Hello") } }
        listOf(display, display + 1).forEach { packets.serverSends(steve.id, pairing.copy(entityId = it)) }
        packets.clearReceived(steve.id)
        inline = false
        texts.forEach { it.send(steve.id, Component.text("Lost")) }
        afterWorldRead = { error("the world cannot be read") }
        assertThrows<IllegalStateException> { queued.removeFirst()() }
        afterWorldRead = {}

        texts.forEach { it.send(steve.id, Component.text("Goodbye")) }
        assertEquals(1, queued.size)
        queued.removeFirst()()
        assertEquals(List(2) { Component.text("Goodbye") }, packets.received(steve.id).map(::textIn))
    }

    @Test
    fun `a turn reported as never coming only after its viewer is back ends nothing of their new session`() {
        val text = engine.attach(overworld, display) { Component.text("Hello") }
        packets.serverSends(steve.id, pairing)
        inline = false
        text.send(steve.id, Component.text("Old news"))
        engine.left(steve.id)
        inline = true
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        inline = false
        text.send(steve.id, Component.text("News"))
        retired.removeFirst()()
        assertEquals(setOf(steve.id), text.viewers)
        queued.last()()
        assertEquals(listOf(Component.text("News")), packets.received(steve.id).map(::textIn))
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
    fun `a packet still on its way when its viewer left holds up no text of their next session`() {
        val text = engine.attach(overworld, display) { Component.text("Hello") }
        inline = false
        afterWorldRead = {
            afterWorldRead = {}
            engine.left(steve.id)
        }
        packets.serverSends(steve.id, pairing)
        assertTrue(text.viewers.isEmpty())
        // Nobody runs or reports the work of a viewer who is gone.
        queued.clear()

        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        queued.removeFirst()()
        text.send(steve.id, Component.text("News"))
        queued.removeFirst()()
        assertEquals(listOf(Component.text("Hello"), Component.text("News")), packets.received(steve.id).map(::textIn))
    }

    /** Draws the display again with a text that was read before [meanwhile] ran. */
    private fun ViewerText.redraw(old: String, meanwhile: () -> Unit) = assertInstanceOf(RenderedText::class.java, this)
        .redraw(steve.id) { Component.text(old).also { meanwhile() } }

    @Test
    fun `a text that was still rendering when its viewer got the display again is not sent over the new one`() {
        var greeting = "Old"
        val text = engine.attach(overworld, display) { Component.text(greeting) }
        packets.serverSends(steve.id, pairing)
        text.redraw("Old but different") {
            greeting = "New"
            engine.leftWorld(steve.id, overworld)
            assertEquals(Component.text("New"), textIn(packets.serverSends(steve.id, pairing)))
            packets.clearReceived(steve.id)
        }
        assertTrue(packets.received(steve.id).isEmpty())
    }

    @Test
    fun `a text that began to render before the first one of the same display is not sent over it`() {
        val text = engine.attach(overworld, display) { Component.text("New") }
        inline = false
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        text.redraw("Old") { queued.removeFirst()() }
        while (queued.isNotEmpty()) queued.removeFirst()()
        assertEquals(listOf(Component.text("New")), packets.received(steve.id).map(::textIn))

        // The other way round it is the newer one, and replaces a first render that has not begun.
        engine.leftWorld(steve.id, overworld)
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        text.redraw("Newer") {}
        queued.removeFirst()()
        assertEquals(listOf(Component.text("Newer")), packets.received(steve.id).map(::textIn))
    }

    @Test
    fun `a redraw that waits in the queue is kept over one that began before it`() {
        val text = engine.attach(overworld, display) { Component.text("First") }
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        inline = false
        text.redraw("Old") { text.redraw("New") {} }
        queued.removeFirst()()
        assertEquals(listOf(Component.text("New")), packets.received(steve.id).map(::textIn))
    }

    @Test
    fun `a text closed before its viewer's thread came to it is not rendered`() {
        var renders = 0
        val text = engine.attach(overworld, display) { Component.text("Hello ${++renders}") }
        inline = false
        packets.serverSends(steve.id, pairing)
        text.close()
        queued.removeFirst()()
        assertEquals(0, renders)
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
