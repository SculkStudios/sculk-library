package studio.sculk.network

import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.capability.Capability
import studio.sculk.messaging.PluginChannel
import studio.sculk.messaging.PluginMessaging

/**
 * Frames over plugin messaging, the channel between a proxy and its backends that needs no extra
 * service. Every frame rides on a player's connection: a backend reaches anything only while a
 * player is on it, and the proxy reaches a backend only while a player is connected to that
 * backend. Without one, [carrier] is unavailable and a send fails with [NetworkFailure.NoCarrier];
 * nothing waits for a player to arrive. `sculk-network-valkey` reaches servers with nobody online.
 *
 * A send is at most once and unordered: a frame lost with the player that carried it is not
 * retried, and two frames may take different players' connections and arrive swapped. Move state
 * with [Network.request] and an idempotency key, never with a message.
 *
 * A backend has one peer, the proxy, so it sends everything there; the proxy delivers frames
 * addressed to it and relays the rest, broadcasts included, to the backends they name. The proxy
 * never forwards a frame a client sent on [channel]; a backend cannot tell such a frame from the
 * proxy's, which is why [Network] authenticates every frame. The proxy also drops any frame whose
 * sender is not the backend it came from, so a backend that holds the secret, but is compromised,
 * still cannot speak as the proxy or as another backend.
 */
@SculkExperimental
public class PluginMessagingTransport(private val messaging: PluginMessaging, private val channel: String = DEFAULT_CHANNEL) :
    NetworkTransport {
    init {
        PluginMessaging.requireChannel(channel)
    }

    override val name: String get() = "plugin messaging"

    override val maxFrameSize: Int get() = PluginMessaging.MAX_PAYLOAD

    @Volatile
    private var open: PluginChannel? = null

    override fun carrier(node: String): Capability<Carrier> {
        val reachable = open?.reachable() ?: return Capability.Unavailable("the plugin channel $channel is not open")
        return when {
            !messaging.isProxy -> if (PluginMessaging.PROXY in reachable) {
                Capability.Native(Carrier("a player on this server, through the proxy"))
            } else {
                Capability.Unavailable("no player is online on this server to carry plugin messages")
            }

            node == Network.BROADCAST -> if (reachable.isNotEmpty()) {
                Capability.Native(Carrier("players on ${reachable.sorted().joinToString()}"))
            } else {
                Capability.Unavailable("no backend has a player connected to carry plugin messages")
            }

            node in reachable -> Capability.Native(Carrier("a player on $node"))

            else -> Capability.Unavailable("no player is connected to $node to carry plugin messages")
        }
    }

    override suspend fun send(node: String, frame: ByteArray): SculkResult<Unit> {
        val current = open ?: return NetworkFailure.NoCarrier(node, "the plugin channel $channel is not open")
        val carried = when {
            !messaging.isProxy -> current.send(PluginMessaging.PROXY, frame)
            node == Network.BROADCAST -> current.reachable().map { current.send(it, frame) }.any { it }
            else -> current.send(node, frame)
        }
        return if (carried) SculkResult.ok() else NetworkFailure.NoCarrier(node, reasonFor(node))
    }

    private fun reasonFor(node: String): String = when {
        !messaging.isProxy -> "no player is online on this server to carry plugin messages"
        node == Network.BROADCAST -> "no backend has a player connected"
        else -> "no player is connected to $node"
    }

    override suspend fun open(local: String, inbound: TransportInbound): SculkResult<SculkHandle> {
        check(open == null) { "This transport is already open." }
        val opened = messaging.open(channel) { from, payload -> arrived(local, from, payload, inbound) }
        open = opened
        return SculkResult.success(
            SculkHandle.once {
                open = null
                opened.close()
            },
        )
    }

    private fun arrived(local: String, from: String, payload: ByteArray, inbound: TransportInbound) {
        if (!messaging.isProxy) return inbound.receive(payload)
        val current = open ?: return
        // The source is the one name a backend cannot lie about; a frame claiming another is forged.
        if (FrameCodec.peekSender(payload) != from) return
        // A relay forwards without judging: each recipient authenticates the frame itself.
        when (val to = FrameCodec.peekRecipient(payload)) {
            null, local -> inbound.receive(payload)

            Network.BROADCAST -> {
                inbound.receive(payload)
                current.reachable().filter { it != from }.forEach { current.send(it, payload) }
            }

            else -> current.send(to, payload)
        }
    }

    @SculkExperimental
    public companion object {
        public const val DEFAULT_CHANNEL: String = "sculk:net"
    }
}
