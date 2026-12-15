package studio.sculk.network

import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.capability.Capability

/**
 * Moves opaque frames between named nodes. A transport neither reads nor trusts what it carries:
 * [Network] signs, checks and decodes every frame, so a transport only has to deliver bytes.
 * Every member may be called from any thread.
 */
@SculkExperimental
public interface NetworkTransport {
    /** A short name for diagnostics, such as `plugin messaging`. */
    public val name: String

    /** The largest frame, in bytes, this transport carries end to end. */
    public val maxFrameSize: Int

    /**
     * Whether a frame sent to [node] now would leave this node, and what would carry it. Unavailable
     * says why not, such as no player being online to carry a plugin message. [node] may be
     * [Network.BROADCAST].
     */
    public fun carrier(node: String): Capability<Carrier>

    /**
     * Sends [frame] to [node], or to every node it reaches for [Network.BROADCAST]. Fails with
     * [NetworkFailure.NoCarrier] when nothing can carry it now; nothing is queued. Any context.
     */
    public suspend fun send(node: String, frame: ByteArray): SculkResult<Unit>

    /**
     * Starts delivering frames addressed to [local], and broadcasts, to [inbound], until the
     * returned handle is closed. Called once per transport.
     */
    public suspend fun open(local: String, inbound: TransportInbound): SculkResult<SculkHandle>
}

/** Receives frames from a transport. */
@SculkExperimental
public fun interface TransportInbound {
    /** Called on the transport's thread, which may be a network thread: it must not block. [frame] belongs to the receiver. */
    public fun receive(frame: ByteArray)
}

/** A network's inbound end, for a transport that only one node of a name may use at a time. */
@SculkInternal
public interface ExclusiveInbound : TransportInbound {
    /** Called once when the transport stopped by itself because another node took this one's name; [reason] says so. */
    public fun lost(reason: String)
}

/** What carries frames to a node, for diagnostics, such as `a player on lobby` or `Valkey pub/sub`. */
@SculkExperimental
public class Carrier(public val description: String) {
    override fun equals(other: Any?): Boolean = other is Carrier && other.description == description

    override fun hashCode(): Int = description.hashCode()

    override fun toString(): String = "Carrier($description)"
}
