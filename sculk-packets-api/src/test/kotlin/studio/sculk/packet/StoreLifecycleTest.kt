package studio.sculk.packet

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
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

    /** Keeps what is sent, in order, and runs a test's step where the engine calls out. */
    private class RecordingBackend : PacketBackend {
        lateinit var sink: PacketSink
        val worlds = HashMap<UUID, WorldKey>()
        val sent = mutableListOf<ClientboundPacket>()
        private var ids = 0

        override val name: String get() = "Recording"
        override val types: Set<PacketType<*>> get() = PacketType.ALL.toSet()
        override val teleports: Boolean get() = true

        override fun start(sink: PacketSink): SculkHandle {
            this.sink = sink
            return SculkHandle.once {}
        }

        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean = sent.add(packet)

        override fun nextEntityId(world: WorldKey): Int = ++ids

        override fun world(viewer: UUID): WorldKey? = worlds[viewer]

        override fun entity(viewer: UUID): EntityRef? = null

        override fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) = Unit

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
