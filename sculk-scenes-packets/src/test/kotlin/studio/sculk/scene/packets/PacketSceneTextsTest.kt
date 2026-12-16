package studio.sculk.scene.packets

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.WorldKey
import studio.sculk.packet.DestroyEntities
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityValues
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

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
}
