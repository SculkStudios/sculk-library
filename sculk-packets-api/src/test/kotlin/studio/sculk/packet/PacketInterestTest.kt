package studio.sculk.packet

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkHandle
import studio.sculk.execution.EntityRef
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.LazyBlocks
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketKeys
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.PacketVerdict
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.testkit.FakeRuntime
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** A backend reads a packet's key first and decodes only what some handler claims, as the real ones do. */
class PacketInterestTest {
    private val runtime = FakeRuntime().apply { start() }
    private val backend = PeekingBackend()
    private val packets = packetsOver(runtime, runtime.scope, backend)
    private val steve = UUID(0, 1)
    private val alex = UUID(0, 2)
    private val stone = PacketBlock("minecraft:stone")
    private val gold = PacketBlock("minecraft:gold_block")

    @AfterEach
    fun close() = runtime.close()

    private fun metadata(entityId: Int) = EntityMetadata(entityId, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("x")) })

    @Test
    fun `metadata of entities no guard claims is never decoded`() {
        val seen = AtomicInteger()
        packets.guardEntities(PacketType.ENTITY_METADATA, { _, id -> id == 42 }) { seen.incrementAndGet() }
        repeat(100) { backend.serverSends(steve, metadata(1000 + it)) }
        backend.serverSends(steve, metadata(42))
        assertEquals(1, backend.decoded.get())
        assertEquals(1, seen.get())
    }

    @Test
    fun `a plain guard claims every packet of its type`() {
        packets.guardEntities(PacketType.ENTITY_METADATA, { _, _ -> false }) {}
        packets.guard(PacketType.ENTITY_METADATA) {}
        backend.serverSends(steve, metadata(7))
        assertEquals(1, backend.decoded.get())
    }

    @Test
    fun `block packets are decoded only for a viewer with client blocks in that chunk`() {
        val blocks = packets.blocks(runtime.scope)
        backend.worlds[steve] = WORLD
        backend.worlds[alex] = WORLD
        blocks.set(steve, WORLD, BlockPosition(1, 64, 1), gold)
        backend.serverSends(alex, BlockChange(BlockPosition(1, 64, 1), stone))
        backend.serverSends(steve, BlockChange(BlockPosition(100, 64, 100), stone))
        backend.serverSends(steve, MultiBlockChange(mapOf(BlockPosition(100, 64, 100) to stone)))
        assertEquals(0, backend.decoded.get())
        backend.serverSends(steve, BlockChange(BlockPosition(2, 64, 2), stone))
        assertEquals(1, backend.decoded.get())
    }

    @Test
    fun `a multi-block rewrite reads and writes back only the blocks under client blocks`() {
        val blocks = packets.blocks(runtime.scope)
        backend.worlds[steve] = WORLD
        blocks.set(steve, WORLD, BlockPosition(1, 64, 1), gold)
        val read = AtomicInteger()
        val positions = (0 until 16).map { BlockPosition(it, 64, 1) }
        val lazy = LazyBlocks.of(positions) {
            read.incrementAndGet()
            stone
        }
        val original = MultiBlockChange(lazy)
        val replaced = (backend.serverSendsRaw(steve, original) as PacketVerdict.Replace).packet as MultiBlockChange
        assertEquals(1, read.get(), "only the block under the client block was converted")
        assertEquals(mapOf(BlockPosition(1, 64, 1) to gold), LazyBlocks.changed(original, replaced))
        assertEquals(gold, replaced.changes[BlockPosition(1, 64, 1)])
    }

    @Test
    fun `an entity-keyed guard refuses a type that names no single entity`() {
        assertThrows<IllegalArgumentException> { packets.guardEntities(PacketType.DESTROY_ENTITIES, { _, _ -> true }) {} }
    }

    @Test
    fun `the engine answers interest per viewer and key`() {
        packets.guardEntities(PacketType.ENTITY_METADATA, { viewer, id -> viewer == steve && id == 5 }) {}
        val sink = backend.sink
        assertTrue(sink.interested(PacketType.ENTITY_METADATA, steve, PacketKeys.entity(5)))
        assertFalse(sink.interested(PacketType.ENTITY_METADATA, alex, PacketKeys.entity(5)))
        assertFalse(sink.interested(PacketType.SPAWN_ENTITY, steve, PacketKeys.entity(5)))
    }

    private class PeekingBackend : PacketBackend {
        lateinit var sink: PacketSink
        val decoded = AtomicInteger()
        val worlds = HashMap<UUID, WorldKey>()

        override val name: String get() = "Peeking"
        override val types: Set<PacketType<*>> get() = PacketType.ALL.toSet()
        override val teleports: Boolean get() = true

        override fun start(sink: PacketSink): SculkHandle {
            this.sink = sink
            return SculkHandle.once {}
        }

        fun serverSends(viewer: UUID, packet: ClientboundPacket) {
            serverSendsRaw(viewer, packet)
        }

        // The key is what a real backend reads without decoding; the packet stands for the full decode.
        fun serverSendsRaw(viewer: UUID, packet: ClientboundPacket): PacketVerdict? {
            if (!sink.wants(packet.type)) return null
            val key = PacketKeys.of(packet)
            if (key != null && !sink.interested(packet.type, viewer, key)) return null
            decoded.incrementAndGet()
            return sink.received(viewer, packet)
        }

        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean = true

        override fun nextEntityId(world: WorldKey): Int = 1

        override fun world(viewer: UUID): WorldKey? = worlds[viewer]

        override fun entity(viewer: UUID): EntityRef? = null

        override fun connection(viewer: UUID): Any? = null

        override fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) = Unit

        override fun protocolVersion(viewer: UUID): Int? = null

        override fun reach(viewer: UUID): ViewerReach? = null

        override fun kick(viewer: UUID, reason: String) = Unit
    }

    private companion object {
        val WORLD = WorldKey("minecraft:overworld")
    }
}
