package studio.sculk.packet

import studio.sculk.SculkHandle
import studio.sculk.execution.EntityRef
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.ViewerReach
import java.util.UUID

/** Keeps what is sent, in order, and runs a test's step where the engine calls out. */
internal class RecordingBackend : PacketBackend {
    lateinit var sink: PacketSink
    val worlds = HashMap<UUID, WorldKey>()
    val players = HashMap<UUID, EntityRef>()

    /** What the client was sent, with each restoring of real blocks among it. */
    val client = mutableListOf<Any>()
    val sent: List<ClientboundPacket> get() = client.filterIsInstance<ClientboundPacket>()

    /** The world the viewer was in when each packet was sent. */
    val sentIn = mutableListOf<WorldKey?>()
    var ownedBy: (UUID) -> Boolean = { true }
    var onNextId: () -> Unit = {}

    /** Runs once the world was read, as whatever another thread does next. */
    var afterWorldRead: () -> Unit = {}
    var onSend: () -> Unit = {}
    var onRestore: () -> Unit = {}
    var nextId: (WorldKey) -> Int = { ++ids }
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
        sentIn += worlds[viewer]
        return client.add(packet)
    }

    override fun nextEntityId(world: WorldKey): Int {
        onNextId()
        return nextId(world)
    }

    override fun world(viewer: UUID): WorldKey? = worlds[viewer].also { afterWorldRead() }

    override fun entity(viewer: UUID): EntityRef? = players[viewer]

    override fun owns(viewer: UUID): Boolean = ownedBy(viewer)

    override fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) {
        onRestore()
        client += "restored"
    }

    override fun protocolVersion(viewer: UUID): Int? = null

    override fun reach(viewer: UUID): ViewerReach? = null

    override fun kick(viewer: UUID, reason: String) = Unit
}
