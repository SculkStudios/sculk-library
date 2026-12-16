package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import net.kyori.adventure.text.Component
import studio.sculk.SculkHandle
import studio.sculk.execution.EntityRef
import studio.sculk.execution.WorldKey
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityValues
import studio.sculk.packet.GuardFailure
import studio.sculk.packet.PacketBlock
import studio.sculk.packet.PacketPriority
import studio.sculk.packet.PacketType
import studio.sculk.packet.packetsOver
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketKeys
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.PacketVerdict
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.testkit.FakeRuntime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * What a packet backend asks Sculk on the network thread for every packet the server sends, before
 * it decodes one: whether any handler wants the type and whether one claims the packet's key. The
 * server sends far more packets than Sculk claims, so the unclaimed answers must cost next to nothing.
 *
 * The guard is the one per-viewer scene text installs: it claims metadata of the text displays it
 * draws. Client blocks claim block packets in chunks where a viewer has one.
 */
@State(Scope.Benchmark)
class PacketBenchmark {
    private val runtime = FakeRuntime()
    private val backend = BenchBackend()
    private val idle = BenchBackend()
    private val viewer = UUID(0, 1)
    private val other = UUID(0, 2)
    private val attached = ConcurrentHashMap<Int, Unit>()
    private val drawn = EntityMetadata(7, EntityValues.of { set(EntityField.TEXT, Component.text("shared")) })
    private val text = Component.text("Viewer's own")

    @Setup
    fun setUp() {
        runtime.start()
        packetsOver(runtime, runtime.scope.child("idle"), idle)
        val packets = packetsOver(runtime, runtime.scope.child("busy"), backend)
        (0 until 50).forEach { attached[it] = Unit }
        packets.guardEntities(PacketType.ENTITY_METADATA, { _, id -> attached.containsKey(id) }, PacketPriority.LOWEST, GuardFailure.PASS) {
            it.packet = it.packet.copy(values = it.packet.values.with(EntityField.TEXT, text))
        }
        backend.worlds[viewer] = WORLD
        backend.worlds[other] = WORLD
        packets.blocks(runtime.scope).set(other, WORLD, BlockPosition(1, 64, 1), PacketBlock("minecraft:gold_block"))
    }

    @TearDown
    fun tearDown() = runtime.close()

    /** A server metadata packet when nothing of Sculk handles metadata. */
    @Benchmark
    fun noHandler(): Boolean = idle.sink.wants(PacketType.ENTITY_METADATA)

    /** Metadata of an entity no guard claims: the common case on a server with per-viewer scene text. */
    @Benchmark
    fun unclaimedEntity(): Boolean =
        backend.sink.wants(PacketType.ENTITY_METADATA) && backend.sink.interested(PacketType.ENTITY_METADATA, viewer, PacketKeys.entity(5_000))

    /** A block change in a chunk where the viewer has no client blocks, while another viewer has some. */
    @Benchmark
    fun unclaimedBlock(): Boolean =
        backend.sink.wants(PacketType.BLOCK_CHANGE) && backend.sink.interested(PacketType.BLOCK_CHANGE, viewer, PacketKeys.chunk(40, 40))

    /** Metadata of a drawn text display: claimed, handed to the guard and rewritten with the viewer's text. */
    @Benchmark
    fun claimedEntity(): PacketVerdict {
        check(backend.sink.interested(PacketType.ENTITY_METADATA, viewer, PacketKeys.entity(drawn.entityId)))
        return backend.sink.received(viewer, drawn)
    }

    private class BenchBackend : PacketBackend {
        lateinit var sink: PacketSink
        val worlds = HashMap<UUID, WorldKey>()

        override val name: String get() = "Bench"
        override val types: Set<PacketType<*>> = PacketType.ALL.toSet()
        override val teleports: Boolean get() = true

        override fun start(sink: PacketSink): SculkHandle {
            this.sink = sink
            return SculkHandle.once {}
        }

        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean = true

        override fun nextEntityId(world: WorldKey): Int = 1

        override fun world(viewer: UUID): WorldKey? = worlds[viewer]

        override fun entity(viewer: UUID): EntityRef? = null

        override fun connection(viewer: UUID): Any? = worlds[viewer]

        override fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) = Unit

        override fun protocolVersion(viewer: UUID): Int? = null

        override fun reach(viewer: UUID): ViewerReach? = null

        override fun kick(viewer: UUID, reason: String) = Unit
    }

    private companion object {
        val WORLD = WorldKey("minecraft:overworld")
    }
}
