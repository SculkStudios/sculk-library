package studio.sculk.packet.spi

import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.EntityRef
import studio.sculk.execution.WorldKey
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.Packet
import studio.sculk.packet.PacketType
import studio.sculk.runtime.SculkRuntime
import java.util.UUID

/**
 * Finds and starts one backend. A provider class links only the platform API; it checks that its
 * packet plugin is enabled before loading the backend class by name, so the backend never links on
 * a server without that plugin.
 */
@SculkInternal
public interface PacketBackendProvider {
    /** The packet plugin, as an operator would name it. */
    public val name: String

    /** The backend for [runtime]'s plugin, or why this server cannot have one. */
    public fun create(runtime: SculkRuntime): SculkResult<PacketBackend>
}

/** One packet plugin, seen through the operations Sculk needs. Thread-safe; every call may come from any thread. */
@SculkInternal
public interface PacketBackend {
    /** The plugin and its version, such as `PacketEvents 2.15.0`. */
    public val name: String

    /** The types it decodes for handlers; it can send every [ClientboundPacket] regardless. */
    public val types: Set<PacketType<*>>

    /** Whether it sends [studio.sculk.packet.TeleportEntity]; without, virtual entities move by spawning again. */
    public val teleports: Boolean

    /** Whether it can send [type] on this server; teleports are answered by [teleports]. */
    public fun sends(type: PacketType<*>): Boolean =
        type != PacketType.TRACKED_WAYPOINT && type != PacketType.TOAST && type != PacketType.PLAYER_LIST_NAME

    /**
     * Starts delivering modelled packets, chunk sends and departures to [sink], until the handle
     * closes. Packets reach the sink on the connection's thread; chunk sends on the viewer's.
     */
    public fun start(sink: PacketSink): SculkHandle

    /**
     * Sends [packet] to [viewer]; [silently] skips every listener, Sculk's own included. False when
     * the viewer is not online. A [studio.sculk.packet.TeleportEntity] only when [teleports].
     */
    public fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean

    /** A fresh entity id the server will never give a real entity in [world]. */
    public fun nextEntityId(world: WorldKey): Int

    /** The world [viewer] is in, or null when they are not online. */
    public fun world(viewer: UUID): WorldKey?

    /** [viewer] for the execution layer, or null when they are not online. */
    public fun entity(viewer: UUID): EntityRef?

    /**
     * What stands for [viewer]'s connection: the same object from join to quit, whatever world they are in, and
     * another once they rejoin. Null when they are not online.
     */
    public fun connection(viewer: UUID): Any?

    /**
     * Whether the calling thread owns [viewer], so they cannot change worlds while it sends to them; false when
     * they are not online. True for a backend without a server, where nothing moves them meanwhile.
     */
    public fun owns(viewer: UUID): Boolean = true

    /**
     * Sends [viewer] the real blocks at [positions] in [world], each as it is when it is sent. Called on the
     * viewer's own thread while they are in that world; a chunk their client does not have needs nothing.
     */
    public fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>)

    /** The protocol version [viewer]'s client speaks, which differs from the server's behind ViaVersion; null when not online. */
    public fun protocolVersion(viewer: UUID): Int?

    /** Where [viewer]'s eyes are and how far they reach an entity; called on the viewer's own thread. Null when not online. */
    public fun reach(viewer: UUID): ViewerReach?

    /** Disconnects [viewer], showing them [reason]; called on the viewer's own thread. */
    public fun kick(viewer: UUID, reason: String)
}

/** A viewer's eye position in [world] and their entity interaction range, in blocks. */
@SculkInternal
public class ViewerReach(public val world: WorldKey, public val eye: EntityPosition, public val range: Double)

/** Where a backend delivers what it sees. */
@SculkInternal
public interface PacketSink {
    /** Whether anything handles [type]; a backend decodes nothing else. Cheap and thread-safe. */
    public fun wants(type: PacketType<*>): Boolean

    /**
     * Whether anything handles a [type] packet to or from [viewer] about [key], as [PacketKeys] reads it from
     * the packet before the rest is decoded. A backend that can read the key cheaply skips decoding a packet
     * this answers false for, which most metadata and block packets are. Cheap and thread-safe.
     */
    public fun interested(type: PacketType<*>, viewer: UUID, key: Long): Boolean

    /** [packet] travelling to or from [viewer]; what the backend must do with it. */
    public fun received(viewer: UUID, packet: Packet): PacketVerdict

    /** The server has just sent [viewer] chunk [chunkX], [chunkZ] of [world], which replaces what the client had there. */
    public fun chunkSent(viewer: UUID, world: WorldKey, chunkX: Int, chunkZ: Int)

    /** [viewer] left the server. */
    public fun left(viewer: UUID)
}

/** What a backend does with a packet after the handlers ran. */
@SculkInternal
public sealed interface PacketVerdict {
    /** Let it pass as it was. */
    @SculkInternal
    public data object Keep : PacketVerdict

    /** Drop it. */
    @SculkInternal
    public data object Cancel : PacketVerdict

    /** Send or receive [packet] instead; always the same type. */
    @SculkInternal
    public data class Replace(public val packet: Packet) : PacketVerdict
}
