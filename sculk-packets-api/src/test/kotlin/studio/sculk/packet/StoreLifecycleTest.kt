package studio.sculk.packet

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkHandle
import studio.sculk.execution.EntityRef
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.testkit.FakeRuntime
import java.util.UUID

/** What virtual entities and client blocks leave on a client and in their scopes, whatever a close or a world change interrupts. */
class StoreLifecycleTest {
    private val runtime = FakeRuntime().apply { start() }
    private val backend = RecordingBackend()
    private val packets = packetsOver(runtime, runtime.scope, backend)
    private val steve = UUID(0, 1)

    @AfterEach
    fun close() = runtime.close()

    @Test
    fun `an entity is never destroyed by id in a world it does not stand in`() {
        val entities = packets.entities(runtime.scope)
        backend.worlds[steve] = NETHER
        val hidden = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        val closed = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        assertTrue(hidden.hide(steve))
        closed.close()
        assertEquals(emptyList<ClientboundPacket>(), backend.sent)

        backend.worlds[steve] = OVERWORLD
        val left = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        backend.worlds[steve] = NETHER
        entities.close()
        assertTrue(left.isClosed)
        assertEquals(listOf<Class<*>>(SpawnEntity::class.java), backend.sent.map { it.javaClass })
    }

    @Test
    fun `a spawn overtaken by its store closing leaves no entity behind`() {
        val entities = packets.entities(runtime.scope)
        backend.worlds[steve] = OVERWORLD
        backend.onNextId = entities::close
        assertThrows<IllegalStateException> { entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve)) }
        backend.sink.chunkSent(steve, OVERWORLD, 0, 0)
        assertEquals(emptyList<ClientboundPacket>(), backend.sent)
        assertTrue(entities.all.isEmpty())
    }

    @Test
    fun `client blocks sent while their store closes are restored afterwards`() {
        val blocks = packets.blocks(runtime.scope)
        val origin = BlockPosition(0, 64, 0)
        backend.worlds[steve] = OVERWORLD
        backend.onWorldRead = blocks::close
        blocks.set(steve, OVERWORLD, origin, PacketBlock("minecraft:gold_block"))
        assertEquals(listOf<Any>("restored", BlockChange(origin, PacketBlock("minecraft:gold_block")), "restored"), backend.client)
        assertNull(blocks.find(steve, OVERWORLD, origin))
    }

    /** Keeps what is sent, in order, and runs a test's step where the engine calls out. */
    private class RecordingBackend : PacketBackend {
        lateinit var sink: PacketSink
        val worlds = HashMap<UUID, WorldKey>()

        /** What the client was sent, with each restoring of real blocks among it. */
        val client = mutableListOf<Any>()
        val sent: List<ClientboundPacket> get() = client.filterIsInstance<ClientboundPacket>()
        var onNextId: () -> Unit = {}
        var onWorldRead: () -> Unit = {}
        private var ids = 0

        override val name: String get() = "Recording"
        override val types: Set<PacketType<*>> get() = PacketType.ALL.toSet()
        override val teleports: Boolean get() = true

        override fun start(sink: PacketSink): SculkHandle {
            this.sink = sink
            return SculkHandle.once {}
        }

        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean = client.add(packet)

        override fun nextEntityId(world: WorldKey): Int {
            onNextId()
            return ++ids
        }

        override fun world(viewer: UUID): WorldKey? {
            onWorldRead()
            return worlds[viewer]
        }

        override fun entity(viewer: UUID): EntityRef? = null

        override fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) {
            client += "restored"
        }

        override fun protocolVersion(viewer: UUID): Int? = null

        override fun reach(viewer: UUID): ViewerReach? = null

        override fun kick(viewer: UUID, reason: String) = Unit
    }

    private companion object {
        val OVERWORLD = WorldKey("minecraft:overworld")
        val NETHER = WorldKey("minecraft:the_nether")
        val HERE = EntityPosition(0.0, 64.0, 0.0)
    }
}
