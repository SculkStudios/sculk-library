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
import studio.sculk.getOrThrow
import studio.sculk.packet.spi.EntityLayout
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.PacketVerdict
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.testkit.FakeRuntime
import studio.sculk.version.MinecraftVersion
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
    fun `changing one flag keeps the others on the client as a fresh spawn would show them`() {
        val version = MinecraftVersion.parse("26.3").getOrThrow()
        backend.worlds[steve] = OVERWORLD
        val invisible = EntityValues.of { set(EntityField.INVISIBLE, true) }
        val entity = packets.entities(runtime.scope).spawn("minecraft:armor_stand", OVERWORLD, HERE, invisible, listOf(steve))
        fun lastFlags() = EntityLayout.encode((backend.sent.last() as EntityMetadata).values, version).single().value

        entity.update(EntityValues.of { set(EntityField.GLOWING, true) })
        assertEquals(0x60.toByte(), lastFlags())
        backend.sink.chunkSent(steve, OVERWORLD, 0, 0)
        assertEquals(0x60.toByte(), lastFlags())
        entity.update(EntityValues.of { set(EntityField.GLOWING, false) })
        assertEquals(0x20.toByte(), lastFlags())
        entity.update(EntityValues.of { set(EntityField.SILENT, true) })
        assertEquals(listOf(EntityField.SILENT), (backend.sent.last() as EntityMetadata).values.fields)
    }

    @Test
    fun `a store closed by its scope or by hand is owned by nobody afterwards`() {
        // The first store registers the engine's one click guard, which stays.
        packets.entities(runtime.scope).close()
        val before = runtime.scope.resources.snapshot()
        repeat(3) {
            val session = runtime.scope.child("session")
            packets.entities(session)
            packets.blocks(session)
            session.close()
        }
        val byHand = runtime.scope.child("by hand")
        packets.entities(byHand).close()
        packets.blocks(byHand).close()
        assertEquals(0, byHand.resources.snapshot().resources)
        byHand.close()
        assertEquals(before.resources, runtime.scope.resources.snapshot().resources)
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

    @Test
    fun `a click is matched while the entity is being sent to its viewers`() {
        backend.worlds[steve] = OVERWORLD
        val entity = packets.entities(runtime.scope).spawn("minecraft:interaction", OVERWORLD, HERE, viewers = listOf(steve))
        val click = InteractEntity(entity.entityId, InteractEntity.Action.ATTACK, null, sneaking = false)
        var verdict: PacketVerdict? = null
        backend.onSend = {
            backend.onSend = {}
            // Another connection's thread, while this one holds the entity for the whole send.
            Thread { verdict = backend.sink.received(steve, click) }.apply { start() }.join(5_000)
        }
        entity.move(EntityPosition(1.0, 64.0, 0.0))
        assertEquals(PacketVerdict.Cancel, verdict)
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
        var onSend: () -> Unit = {}
        private var ids = 0

        override val name: String get() = "Recording"
        override val types: Set<PacketType<*>> get() = PacketType.ALL.toSet()
        override val teleports: Boolean get() = true

        override fun start(sink: PacketSink): SculkHandle {
            this.sink = sink
            return SculkHandle.once {}
        }

        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean {
            onSend()
            return client.add(packet)
        }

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
