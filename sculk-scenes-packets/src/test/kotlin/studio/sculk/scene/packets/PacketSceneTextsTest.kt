package studio.sculk.scene.packets

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.WorldKey
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.DestroyEntities
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityValues
import studio.sculk.packet.Packets
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** One shared display, a different text on each client, over `FakePackets` with no server. */
class PacketSceneTextsTest {
    private val runtime = FakeRuntime().apply { start() }
    private val packets = FakePackets(runtime)
    private val world = WorldKey("minecraft:overworld")
    private val steve = FakeEntity("Player Steve")
    private val alex = FakeEntity("Player Alex")
    private val scope = runtime.scope.resources.child("texts")
    private val texts = PacketSceneTexts(packets, scope)
    private val names = mapOf(steve.id to "Steve", alex.id to "Alex")
    private val renders = ConcurrentHashMap<UUID, Int>()
    private val display = 42

    init {
        packets.join(steve, world)
        packets.join(alex, world)
    }

    @AfterEach
    fun close() = runtime.close()

    private val pairing = EntityMetadata(display, EntityValues.of { set(EntityField.CUSTOM_NAME_VISIBLE, false) })

    private fun attach() = texts.attach(UUID(0, 1), display) { viewer ->
        renders.merge(viewer, 1, Int::plus)
        Component.text("Hello ${names[viewer]}")
    }

    private fun textIn(packet: Any?): Component? = (packet as? EntityMetadata)?.values?.takeIf {
        it.has(EntityField.TEXT)
    }?.value(EntityField.TEXT)

    @Test
    fun `each client gets its own text in the metadata the server sends, rendered once per viewer`() {
        attach()
        assertEquals(Component.text("Hello Steve"), textIn(packets.serverSends(steve.id, pairing)))
        assertEquals(Component.text("Hello Alex"), textIn(packets.serverSends(alex.id, pairing)))
        val later = packets.serverSends(steve.id, pairing)
        assertEquals(Component.text("Hello Steve"), textIn(later))
        assertEquals(false, (later as EntityMetadata).values.value(EntityField.CUSTOM_NAME_VISIBLE), "the server's own fields pass")
        assertEquals(mapOf(steve.id to 1, alex.id to 1), renders.toMap())
    }

    @Test
    fun `a new text is sent only to viewers who have the entity, and only when it differs`() {
        val text = attach()
        packets.serverSends(steve.id, pairing)
        packets.clearReceived(steve.id)
        text.send(steve.id, Component.text("Hi Steve"))
        text.send(steve.id, Component.text("Hi Steve"))
        text.send(alex.id, Component.text("Hi Alex"))
        assertEquals(listOf(Component.text("Hi Steve")), packets.received(steve.id).map(::textIn))
        assertTrue(packets.received(alex.id).isEmpty(), "Alex's client never had the entity")
        assertEquals(setOf(steve.id), text.viewers)
    }

    @Test
    fun `a destroyed entity, a departed viewer and a closed text stop being drawn`() {
        val text = attach()
        packets.serverSends(steve.id, pairing)
        packets.serverSends(alex.id, pairing)
        packets.serverSends(steve.id, DestroyEntities(listOf(display)))
        texts.left(alex.id)
        assertEquals(emptySet<UUID>(), text.viewers)
        text.close()
        assertFalse(packets.serverSends(steve.id, pairing).let(::textIn) != null, "a closed text leaves the server's metadata alone")
    }

    @Test
    fun `closing the scope stops every rewrite`() {
        attach()
        scope.close()
        assertEquals(pairing, packets.serverSends(steve.id, pairing))
    }

    @Test
    fun `a viewer's text renders on their own thread, never the network thread, and arrives in a packet of its own`() {
        val queued = CopyOnWriteArrayList<() -> Unit>()
        val deferred = PacketSceneTexts(packets, scope) { _, work -> queued += work }
        val renderedOn = ConcurrentHashMap<UUID, String>()
        deferred.attach(UUID(0, 1), display) { viewer ->
            renderedOn[viewer] = Thread.currentThread().name
            Component.text("Hello ${names[viewer]}")
        }
        packets.clearReceived(steve.id)
        val first = packets.serverSends(steve.id, pairing)
        assertTrue(renderedOn.isEmpty(), "nothing renders on the thread carrying the packet")
        Thread({ queued.forEach { it() } }, "viewer-thread").apply { start() }.join(5_000)
        assertEquals(null, textIn(first), "the tracking packet passes with the shared text while the viewer's renders")
        assertEquals(mapOf(steve.id to "viewer-thread"), renderedOn.toMap())
        assertEquals(listOf(Component.text("Hello Steve")), packets.received(steve.id).drop(1).map(::textIn))
        assertEquals(Component.text("Hello Steve"), textIn(packets.serverSends(steve.id, pairing)), "later packets carry it")
    }

    /** Many displays every viewer has, whose viewers' threads run only what the test takes from [turns]. */
    private inner class Crowd(displays: Int, viewers: Int, sending: Packets = packets) {
        val turns = ArrayDeque<() -> Unit>()
        var refusing = false
        var inline = true
        var asked: () -> Unit = {}
        val texts = PacketSceneTexts(sending, scope) { _, work ->
            asked()
            check(!refusing) { "no more work" }
            if (inline) work() else turns += work
        }
        val viewers = List(viewers) { FakeEntity("Player $it") }
        val displays = List(displays) { texts.attach(UUID(0, 1), FIRST_ID + it) { Component.text("first") } }

        init {
            this.viewers.forEach { viewer ->
                packets.join(viewer, world)
                pair(viewer)
            }
            inline = false
        }

        fun pair(viewer: FakeEntity) {
            displays.indices.forEach { packets.serverSends(viewer.id, pairing.copy(entityId = FIRST_ID + it)) }
            packets.clearReceived(viewer.id)
        }

        fun change(text: String) = displays.forEach { display -> viewers.forEach { display.send(it.id, Component.text(text)) } }

        fun run() = repeat(turns.size) { turns.removeFirst()() }

        fun received(viewer: FakeEntity): List<Pair<Int, Component?>> =
            packets.received(viewer.id).map { (it as EntityMetadata).entityId to textIn(it) }.also { packets.clearReceived(viewer.id) }

        fun all(text: String) = displays.indices.map { FIRST_ID + it to Component.text(text) }
    }

    @Test
    fun `a change of every display is one turn per viewer and brings each display's newest text`() {
        val crowd = Crowd(displays = 200, viewers = 30)
        crowd.change("second")
        crowd.change("third")
        assertEquals(30, crowd.turns.size, "one turn each, not one for each of 6000 texts")
        crowd.viewers.forEach { assertTrue(packets.received(it.id).isEmpty(), "nothing is sent from the thread that changed it") }
        crowd.run()
        crowd.viewers.forEach { assertEquals(crowd.all("third"), crowd.received(it)) }
        assertTrue(crowd.turns.isEmpty())

        crowd.change("fourth")
        crowd.change("third")
        crowd.run()
        crowd.viewers.forEach { assertTrue(crowd.received(it).isEmpty(), "back to what the client has before its turn came") }
    }

    @Test
    fun `a text that changes during its viewer's turn gets a turn of its own`() {
        val crowd = Crowd(displays = 3, viewers = 1)
        val viewer = crowd.viewers.single()
        crowd.displays[0].send(viewer.id, Component.text("second"))
        val turn = crowd.turns.removeFirst()
        // The turn is being handed over: what is asked for before it runs rides along.
        crowd.displays[1].send(viewer.id, Component.text("second"))
        assertTrue(crowd.turns.isEmpty())
        turn()
        crowd.displays[0].send(viewer.id, Component.text("third"))
        assertEquals(1, crowd.turns.size)
        crowd.run()
        val expected = listOf(FIRST_ID to "second", FIRST_ID + 1 to "second", FIRST_ID to "third")
        assertEquals(expected.map { (id, text) -> id to Component.text(text) }, crowd.received(viewer))
    }

    @Test
    fun `a viewer who left before their turn and came back is not held up by it or sent what it carried`() {
        val crowd = Crowd(displays = 3, viewers = 1)
        val viewer = crowd.viewers.single()
        crowd.change("second")
        val stale = crowd.turns.removeFirst()
        crowd.texts.left(viewer.id)
        // Their new client pairs with the displays; the texts render in turns of their own.
        crowd.pair(viewer)
        crowd.run()
        crowd.received(viewer)
        crowd.change("third")
        assertEquals(1, crowd.turns.size)
        stale()
        assertTrue(crowd.received(viewer).isEmpty(), "the old turn belongs to the old client")
        crowd.run()
        assertEquals(crowd.all("third"), crowd.received(viewer))
    }

    @Test
    fun `a closed display sends nothing in a turn that was waiting, and the others do`() {
        val crowd = Crowd(displays = 3, viewers = 1)
        crowd.change("second")
        crowd.displays[1].close()
        crowd.run()
        assertEquals(listOf(FIRST_ID, FIRST_ID + 2), crowd.received(crowd.viewers.single()).map { it.first })
    }

    @Test
    fun `a text that cannot be sent keeps none of the viewer's other texts from being sent, then or later`() {
        var broken = true
        val failing = object : Packets by packets {
            override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): SculkResult<Unit> {
                check(!broken || (packet as EntityMetadata).entityId != FIRST_ID) { "no room" }
                return packets.send(viewer, packet, silently)
            }
        }
        val crowd = Crowd(displays = 3, viewers = 1, sending = failing)
        val viewer = crowd.viewers.single()
        crowd.change("second")
        assertThrows<IllegalStateException> { crowd.run() }
        assertEquals(crowd.all("second").drop(1), crowd.received(viewer))

        broken = false
        crowd.change("third")
        crowd.run()
        assertEquals(crowd.all("third"), crowd.received(viewer))
    }

    @Test
    fun `a text that could not be sent is sent when it is asked for again, and then not once more`() {
        var failures = 0
        val failing = object : Packets by packets {
            override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): SculkResult<Unit> {
                if (failures-- > 0) return SculkFailure.OperationFailed("send", IllegalStateException("no room"))
                return packets.send(viewer, packet, silently)
            }
        }
        val crowd = Crowd(displays = 1, viewers = 1, sending = failing)
        val viewer = crowd.viewers.single()
        fun ask(text: String): List<Pair<Int, Component?>> {
            crowd.change(text)
            crowd.run()
            return crowd.received(viewer)
        }
        failures = 1
        assertTrue(ask("second").isEmpty())
        assertEquals(crowd.all("second"), ask("second"))
        assertTrue(ask("second").isEmpty())

        // The first text of a new session, which arrives in a packet of its own.
        crowd.texts.left(viewer.id)
        crowd.pair(viewer)
        failures = 1
        crowd.run()
        assertTrue(crowd.received(viewer).isEmpty())
        assertEquals(crowd.all("first"), ask("first"))
        assertTrue(ask("first").isEmpty())
    }

    @Test
    fun `a checked exception from one display's packet keeps no other display's text from the same turn`() {
        val failing = object : Packets by packets {
            override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): SculkResult<Unit> {
                if ((packet as EntityMetadata).entityId == FIRST_ID) throw IOException("connection reset")
                return packets.send(viewer, packet, silently)
            }
        }
        val crowd = Crowd(displays = 3, viewers = 1, sending = failing)
        crowd.change("second")
        assertThrows<IOException> { crowd.run() }
        assertEquals(crowd.all("second").drop(1), crowd.received(crowd.viewers.single()))
    }

    @Test
    fun `work a viewer's thread refuses is asked for again by the next text and the next packet`() {
        val crowd = Crowd(displays = 2, viewers = 1)
        val viewer = crowd.viewers.single()
        crowd.refusing = true
        assertThrows<IllegalStateException> { crowd.displays[0].send(viewer.id, Component.text("second")) }
        crowd.refusing = false
        crowd.change("third")
        assertEquals(1, crowd.turns.size)
        crowd.run()
        assertEquals(crowd.all("third"), crowd.received(viewer))

        crowd.texts.left(viewer.id)
        crowd.refusing = true
        crowd.pair(viewer)
        crowd.refusing = false
        crowd.pair(viewer)
        assertEquals(1, crowd.turns.size, "both displays render in it")
        crowd.run()
        assertEquals(crowd.all("first"), crowd.received(viewer))
    }

    @Test
    fun `a text that joined a turn which is then refused goes with the next one`() {
        val crowd = Crowd(displays = 2, viewers = 1)
        val viewer = crowd.viewers.single()
        crowd.asked = {
            crowd.asked = {}
            crowd.displays[1].send(viewer.id, Component.text("second"))
            crowd.refusing = true
        }
        assertThrows<IllegalStateException> { crowd.displays[0].send(viewer.id, Component.text("second")) }
        crowd.refusing = false
        crowd.displays[0].send(viewer.id, Component.text("third"))
        crowd.run()
        val expected = listOf(FIRST_ID to Component.text("third"), FIRST_ID + 1 to Component.text("second"))
        assertEquals(expected, crowd.received(viewer))
    }

    @Test
    fun `a text asked for while another is being sent is never followed by an older one`() {
        var sending: (Int) -> Unit = {}
        val reentrant = object : Packets by packets {
            override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): SculkResult<Unit> {
                sending((packet as EntityMetadata).entityId)
                return packets.send(viewer, packet, silently)
            }
        }
        val crowd = Crowd(displays = 2, viewers = 1, sending = reentrant)
        val viewer = crowd.viewers.single()
        crowd.change("old")
        crowd.inline = true
        sending = { id -> if (id == FIRST_ID) crowd.displays[1].send(viewer.id, Component.text("new")) }
        crowd.run()
        val expected = listOf(FIRST_ID to Component.text("old"), FIRST_ID + 1 to Component.text("new"))
        assertEquals(expected, crowd.received(viewer))
    }

    @Test
    fun `a text sent while its viewer leaves never holds up their next session`() {
        val crowd = Crowd(displays = 1, viewers = 1)
        val viewer = crowd.viewers.single()
        val text = crowd.displays.single()
        // No hook lies between finding the viewer and queueing, so two threads meet there as often as it takes.
        repeat(20_000) { round ->
            val ready = AtomicInteger()
            fun meet() {
                ready.incrementAndGet()
                while (ready.get() < 2) Thread.onSpinWait()
            }
            val sender = CompletableFuture.runAsync {
                meet()
                text.send(viewer.id, Component.text("old $round"))
            }
            meet()
            crowd.texts.left(viewer.id)
            sender.join()
            // The runner may drop the work of a viewer who left.
            crowd.turns.clear()

            crowd.pair(viewer)
            crowd.run()
            crowd.received(viewer)
            text.send(viewer.id, Component.text("new $round"))
            assertEquals(1, crowd.turns.size, "round $round: nothing runs for the new session")
            crowd.run()
            assertEquals(crowd.all("new $round"), crowd.received(viewer))
        }
    }

    @Test
    fun `a text that fails to render leaves the shared text and never fails the packet`() {
        var works = false
        texts.attach(UUID(0, 1), display) { if (works) Component.text("Hello") else error("placeholder down") }
        assertEquals(pairing, packets.serverSends(steve.id, pairing))
        assertEquals(pairing, packets.serverSends(steve.id, pairing))
        works = true
        assertEquals(Component.text("Hello"), textIn(packets.serverSends(steve.id, pairing)), "the next packet asks again")
    }

    @Test
    fun `another entity's metadata passes untouched`() {
        attach()
        val other = EntityMetadata(7, EntityValues.of { set(EntityField.SILENT, true) })
        assertEquals(other, packets.serverSends(steve.id, other))
    }

    private companion object {
        const val FIRST_ID = 100
    }
}
