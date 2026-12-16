package studio.sculk.packet

import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.map
import studio.sculk.runtime.SculkRuntime
import java.util.UUID

/**
 * Packets for one plugin, over whichever packet plugin the server runs (ADR-0039). Use it only for
 * what the platform cannot do: client-only entities, per-viewer metadata, and reading or changing
 * packets in flight. Paper already sends client blocks, equipment and per-player visibility natively.
 *
 * Thread-safe: call it from any thread; every call returns at once. Handlers run on the connection's
 * network thread, never a tick thread: they may read their event and call [send], and must hand
 * anything that touches the world to the owner's context. Everything registered here ends when the
 * scope it was created with closes.
 */
@SculkExperimental
public interface Packets {
    /** The packet plugin carrying the bytes, with its version, such as `PacketEvents 2.15.0`. */
    public val backend: String

    /**
     * The types the backend decodes. An observer or guard of another type is logged and returned
     * inactive, never called: PacketEvents decodes every type, ProtocolLib all but [PacketType.TELEPORT_ENTITY].
     */
    public val types: Set<PacketType<*>>

    /**
     * Sends [packet] to [viewer]. Guards and observers, this plugin's and other plugins', see it
     * unless [silently]. Fails with [SculkFailure.InvalidInput][studio.sculk.SculkFailure.InvalidInput]
     * when the viewer is not online, and with [UnsupportedCapability][studio.sculk.SculkFailure.UnsupportedCapability]
     * for a packet whose type [canSend] refuses, such as a [TeleportEntity] over ProtocolLib, and with
     * [OperationFailed][studio.sculk.SculkFailure.OperationFailed] when the backend cannot build it.
     *
     * Sends from the calling thread. When a [VirtualEntity] or client block still waits for [viewer]'s own
     * thread, [packet] goes out behind it, so one about an entity just shown arrives after the entity; it
     * succeeds here then, and a failure is logged. It waits as it is now, and is dropped if the viewer leaves
     * the server first or, for one about an entity, a block or a waypoint, the world they are in.
     */
    public fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean = false): SculkResult<Unit>

    /**
     * Whether this server and backend can send [type], a clientbound type: false for [PacketType.TELEPORT_ENTITY] over
     * ProtocolLib, for [PacketType.TRACKED_WAYPOINT] before Minecraft 1.21.6 or where the backend
     * has no way to build it, and for [PacketType.TOAST] and [PacketType.PLAYER_LIST_NAME] over ProtocolLib.
     */
    public fun canSend(type: PacketType<*>): Boolean

    /**
     * Calls [handler] for every [type] packet, after every guard decided, with the outcome. It reads
     * only: the packet and whether it was cancelled.
     */
    public fun <P : Packet> observe(type: PacketType<P>, handler: (ObservedPacket<P>) -> Unit): PacketHandle

    /**
     * Calls [handler] for every [type] packet, in [priority] order with other guards, before
     * observers. It may cancel the packet and, for a [PacketType.rewritable] type, replace it. A
     * handler that throws is contained by [onFailure] and detached after [maxFailures] failures in a row.
     *
     * A serverbound packet a guard cancels never reaches Paper's packet limiter: a guard that acts on
     * what it cancels, such as scheduling work per packet, must limit the client itself.
     */
    public fun <P : Packet> guard(
        type: PacketType<P>,
        priority: PacketPriority = PacketPriority.NORMAL,
        onFailure: GuardFailure = GuardFailure.PASS,
        maxFailures: Int = 10,
        handler: (GuardedPacket<P>) -> Unit,
    ): PacketHandle

    /**
     * As [guard], for [type] packets about the entities [about] claims: it gets the viewer and the entity id,
     * read before the rest of the packet is decoded, and a packet it answers false for is neither decoded for
     * this guard nor handed to it. While only such guards watch a type, the packets nobody claims cost the
     * network thread one cheap read. [about] runs on that thread for every packet, so it must be a map lookup.
     * For the types that name one entity: [PacketType.ENTITY_METADATA], [PacketType.SPAWN_ENTITY],
     * [PacketType.TELEPORT_ENTITY] and [PacketType.INTERACT_ENTITY]; any other throws [IllegalArgumentException].
     */
    public fun <P : Packet> guardEntities(
        type: PacketType<P>,
        about: (viewer: UUID, entityId: Int) -> Boolean,
        priority: PacketPriority = PacketPriority.NORMAL,
        onFailure: GuardFailure = GuardFailure.PASS,
        maxFailures: Int = 10,
        handler: (GuardedPacket<P>) -> Unit,
    ): PacketHandle

    /** Client-only entities owned by [scope], ending with it. */
    public fun entities(scope: SculkScope): VirtualEntities

    /** Client-only blocks owned by [scope], ending with it. */
    public fun blocks(scope: SculkScope): ClientBlocks

    /** The protocol version [viewer]'s client speaks, which a proxy or ViaVersion may make older or newer than the server's. */
    public fun protocolVersion(viewer: UUID): SculkResult<Int>
}

/** A packet as observers see it. */
@SculkExperimental
public interface ObservedPacket<P : Packet> {
    /** The player the packet is going to or coming from. */
    public val viewer: UUID
    public val packet: P

    /** Whether a guard cancelled it, in which case it never arrives. */
    public val cancelled: Boolean
}

/** A packet as a guard sees it: its changes are visible to later guards and to observers. */
@SculkExperimental
public interface GuardedPacket<P : Packet> : ObservedPacket<P> {
    /**
     * The packet as it stands. Replacing it throws [IllegalStateException] unless its type is
     * [PacketType.rewritable] and, for a command, unsigned. A replacement changes what the packet
     * says, not what it is about: one for another entity, for another position, or for more or fewer
     * positions of a multi-block change throws too. Send a packet of your own for those.
     */
    override var packet: P

    /** Set to drop the packet, or back to false to let it pass after all. */
    override var cancelled: Boolean
}

/** Where a guard runs among others: lowest first, so the highest has the last word. */
@SculkExperimental
public enum class PacketPriority { LOWEST, LOW, NORMAL, HIGH, HIGHEST }

/** What happens to a packet when a guard throws. The failure is logged either way. */
@SculkExperimental
public enum class GuardFailure {
    /** The packet continues as it was before this guard: for guards that only decorate. */
    PASS,

    /** The packet is cancelled: for guards that protect, which must not let it through unchecked. */
    DROP,
}

/** A registered observer or guard. Closing it detaches it; closing twice does nothing. */
@SculkExperimental
public interface PacketHandle : SculkHandle {
    /** False once closed, detached after repeated failures, or its scope closed. */
    public val isActive: Boolean
}

/** Class names of the backend providers Sculk ships, in the order [Packets] tries them by default. */
@SculkExperimental
public object PacketBackends {
    /** `sculk-packets-packetevents`, for PacketEvents 2.15.0 or newer. */
    public const val PACKETEVENTS: String = "studio.sculk.packet.packetevents.PacketEventsProvider"

    /** `sculk-packets-protocollib`, best effort, for ProtocolLib 5.4.0 or a newer development build. */
    public const val PROTOCOLLIB: String = "studio.sculk.packet.protocollib.ProtocolLibProvider"

    public val DEFAULT: List<String> = listOf(PACKETEVENTS, PROTOCOLLIB)
}

/**
 * Packets for [runtime]'s plugin over the first of [backends] that this server can run: its module
 * is on the plugin's class path and its packet plugin is enabled. With none, an
 * [UnsupportedCapability][studio.sculk.SculkFailure.UnsupportedCapability] that names what each
 * candidate lacked. Call it once the packet plugin has enabled: from `onEnable` with the plugin
 * declared as a dependency, or later.
 *
 * The first call that finds a backend makes the runtime's one packet engine, and every later call
 * returns it; it closes with the runtime, and everything registered through it with it. A failure is
 * not kept, so a later call tries again. Naming different [backends] once the engine exists throws
 * [IllegalStateException]; null means [PacketBackends.DEFAULT], or whatever the engine was made with.
 */
@SculkExperimental
public fun packets(runtime: SculkRuntime, backends: List<String>? = null): SculkResult<Packets> = synchronized(runtime.services) {
    val engine = runtime.services.find(PacketEngine::class)
    if (engine != null) {
        check(backends == null || backends == engine.requested) {
            "Packets for this plugin already run over ${engine.requested}; pass the same backends on every call, or none."
        }
        return SculkResult.success(engine)
    }
    val requested = backends ?: PacketBackends.DEFAULT
    PacketBackendLoader.load(runtime, requested).map { backend ->
        runtime.services.register(PacketEngine::class, PacketEngine(runtime, runtime.scope, backend, requested))
    }
}
