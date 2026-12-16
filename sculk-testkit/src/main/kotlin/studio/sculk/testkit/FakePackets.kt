package studio.sculk.testkit

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityRef
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.Packet
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.packet.ServerboundPacket
import studio.sculk.packet.packetsOver
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketKeys
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.PacketVerdict
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.runtime.SculkRuntime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * [Packets] for tests, with no server and no packet plugin: the real handler ordering, guards,
 * virtual entities and client blocks over an in-memory connection per viewer. The test plays the
 * server and the clients: [serverSends] and [clientSends] pass a packet through every guard and
 * observer, and [received] lists what a client got.
 *
 * It has no world, so it cannot know which chunks a client has or what the real block at a position
 * is: the test reports chunk sends with [chunkSent], and a restored block shows in [restored]
 * instead of arriving as a packet. It has no protocol either: [Packets.protocolVersion] throws
 * [UnsupportedOperationException] for a viewer joined without one. Thread-safe.
 */
@SculkExperimental
public class FakePackets private constructor(private val connections: Connections, private val engine: Packets) : Packets by engine {
    /** Packets for [runtime]'s plugin whose registrations end when [scope] closes. */
    public constructor(runtime: SculkRuntime, scope: SculkScope = runtime.scope) : this(Connections(), runtime, scope)

    private constructor(connections: Connections, runtime: SculkRuntime, scope: SculkScope) :
        this(connections, packetsOver(runtime, scope, connections))

    /** Connects [viewer] in [world]; [protocolVersion] is what [Packets.protocolVersion] answers for them. */
    public fun join(viewer: EntityRef, world: WorldKey, protocolVersion: Int? = null) {
        connections.viewers[viewer.id] = Connection(viewer, world, protocolVersion)
    }

    /** Moves [viewer] to [world], as a teleport or respawn would; send [chunkSent] for the chunks they then receive. */
    public fun moveTo(viewer: UUID, world: WorldKey) {
        val connection = connections.viewers[viewer] ?: throw IllegalStateException("$viewer has not joined.")
        connection.world = world
    }

    /**
     * Puts [viewer]'s eyes at [eye] with an entity interaction range of [range] blocks, which the reach
     * check on virtual entity clicks measures from. A viewer never placed reaches every entity.
     */
    public fun place(viewer: UUID, eye: EntityPosition, range: Double = 3.0) {
        val connection = connections.viewers[viewer] ?: throw IllegalStateException("$viewer has not joined.")
        connection.eye = eye
        connection.range = range
    }

    /** Why [viewer] was kicked, such as for flooding virtual entity clicks, or null; a kicked viewer has left. */
    public fun kickReason(viewer: UUID): String? = connections.kicked[viewer]

    /** Disconnects [viewer]. */
    public fun leave(viewer: UUID) {
        connections.viewers.remove(viewer)
        connections.sink?.left(viewer)
    }

    /** The server has sent [viewer] a chunk, which in a real client replaces what was there. */
    public fun chunkSent(viewer: UUID, world: WorldKey, chunkX: Int, chunkZ: Int) {
        connections.sink?.chunkSent(viewer, world, chunkX, chunkZ)
    }

    /** The server sends [packet] to [viewer] through every guard and observer; what arrived, or null when cancelled. */
    public fun serverSends(viewer: UUID, packet: ClientboundPacket): ClientboundPacket? = connections.deliver(viewer, packet)

    /** [viewer]'s client sends [packet] through every guard and observer; what reaches the server, or null when cancelled. */
    public fun clientSends(viewer: UUID, packet: ServerboundPacket): ServerboundPacket? =
        connections.pass(viewer, packet) as ServerboundPacket?

    /** Every packet [viewer]'s client received, in order. */
    public fun received(viewer: UUID): List<ClientboundPacket> = connections.viewers[viewer]?.received?.toList().orEmpty()

    /** Forgets what [viewer] received so far. */
    public fun clearReceived(viewer: UUID) {
        connections.viewers[viewer]?.received?.clear()
    }

    /** Positions whose real block [viewer] would have been sent again, in order. */
    public fun restored(viewer: UUID): List<BlockPosition> = connections.viewers[viewer]?.restored?.toList().orEmpty()

    private class Connection(val ref: EntityRef, @Volatile var world: WorldKey, val protocolVersion: Int?) {
        @Volatile var eye: EntityPosition? = null

        // A viewer never placed has no position to measure from, so every entity is within their reach.
        @Volatile var range: Double = Double.POSITIVE_INFINITY
        val received = CopyOnWriteArrayList<ClientboundPacket>()
        val restored = CopyOnWriteArrayList<BlockPosition>()
    }

    private class Connections : PacketBackend {
        val viewers = ConcurrentHashMap<UUID, Connection>()
        val kicked = ConcurrentHashMap<UUID, String>()
        private val ids = AtomicInteger(1_000_000)

        @Volatile var sink: PacketSink? = null

        override val name: String get() = "FakePackets"

        override val types: Set<PacketType<*>> get() = PacketType.ALL.toSet()

        override val teleports: Boolean get() = true

        // It records what it sends, so every clientbound type, waypoints included, can be modelled.
        override fun sends(type: PacketType<*>): Boolean = true

        override fun start(sink: PacketSink): SculkHandle {
            this.sink = sink
            return SculkHandle.once { this.sink = null }
        }

        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean {
            val connection = viewers[viewer] ?: return false
            if (silently) connection.received += packet else deliver(viewer, packet)
            return true
        }

        fun deliver(viewer: UUID, packet: ClientboundPacket): ClientboundPacket? {
            val connection = viewers[viewer] ?: throw IllegalStateException("$viewer has not joined.")
            val arrived = pass(viewer, packet) as ClientboundPacket? ?: return null
            connection.received += arrived
            return arrived
        }

        fun pass(viewer: UUID, packet: Packet): Packet? {
            check(viewers.containsKey(viewer)) { "$viewer has not joined." }
            val sink = sink ?: return packet
            if (!sink.wants(packet.type)) return packet
            // As a real backend does, the key is read first and a packet nobody claims is never decoded.
            val key = PacketKeys.of(packet)
            if (key != null && !sink.interested(packet.type, viewer, key)) return packet
            return when (val verdict = sink.received(viewer, packet)) {
                PacketVerdict.Keep -> packet
                PacketVerdict.Cancel -> null
                is PacketVerdict.Replace -> verdict.packet
            }
        }

        override fun nextEntityId(world: WorldKey): Int = ids.incrementAndGet()

        override fun world(viewer: UUID): WorldKey? = viewers[viewer]?.world

        override fun entity(viewer: UUID): EntityRef? = viewers[viewer]?.ref

        override fun connection(viewer: UUID): Any? = viewers[viewer]

        override fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) {
            viewers[viewer]?.restored?.addAll(positions)
        }

        override fun protocolVersion(viewer: UUID): Int? {
            val connection = viewers[viewer] ?: return null
            return connection.protocolVersion
                ?: throw UnsupportedOperationException("FakePackets has no protocol for $viewer; pass one to join().")
        }

        override fun reach(viewer: UUID): ViewerReach? {
            val connection = viewers[viewer] ?: return null
            return ViewerReach(connection.world, connection.eye ?: EntityPosition(0.0, 0.0, 0.0), connection.range)
        }

        override fun kick(viewer: UUID, reason: String) {
            if (viewers.containsKey(viewer)) kicked[viewer] = reason
            viewers.remove(viewer)
            sink?.left(viewer)
        }
    }
}
