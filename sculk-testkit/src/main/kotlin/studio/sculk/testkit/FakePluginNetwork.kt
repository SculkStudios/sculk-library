package studio.sculk.testkit

import studio.sculk.annotation.SculkExperimental
import studio.sculk.messaging.PluginChannel
import studio.sculk.messaging.PluginMessageReceiver
import studio.sculk.messaging.PluginMessaging

/**
 * A proxy and its backends linked by plugin messaging in memory, with the rules of the real thing:
 * a message travels only on a player's connection, so a server with nobody on it is unreachable and
 * cannot send, and a client's message on a channel the proxy has open is dropped there. A client's
 * message on a channel the proxy has not opened reaches the backend as if from the proxy, which is
 * what a backend must defend against.
 *
 * Delivery is synchronous, on the sending thread. The fake refuses what it cannot model: payloads
 * above [PluginMessaging.MAX_PAYLOAD], malformed or reserved channels, and opening a channel twice.
 *
 * ```kotlin
 * val network = FakePluginNetwork()
 * val proxy = network.proxy
 * val lobby = network.server("lobby")
 * network.connect("Steve", "lobby")
 * ```
 */
@SculkExperimental
public class FakePluginNetwork {
    private val lock = Any()
    private val servers = LinkedHashMap<String, Endpoint>()
    private val players = LinkedHashMap<String, String>()

    /** The proxy's side. */
    public val proxy: PluginMessaging = Endpoint(null)

    /** The backend named [name], created on first use. */
    public fun server(name: String): PluginMessaging = synchronized(lock) { servers.getOrPut(name) { Endpoint(name) } }

    /** Connects [player] to [server], or moves them there; their connection carries messages both ways. */
    public fun connect(player: String, server: String) {
        server(server)
        synchronized(lock) { players[player] = server }
    }

    /** Disconnects [player]; a server left with nobody becomes unreachable. */
    public fun disconnect(player: String) {
        synchronized(lock) { players.remove(player) }
    }

    /**
     * [player]'s client sends [payload] on [channel] towards its server, as a modified client can.
     * Returns whether a backend received it: never when the proxy has [channel] open.
     */
    public fun clientSends(player: String, channel: String, payload: ByteArray): Boolean {
        val target = synchronized(lock) { players[player]?.let(servers::get) } ?: error("$player is not connected.")
        if ((proxy as Endpoint).receiverOf(channel) != null) return false
        val receiver = target.receiverOf(channel) ?: return false
        receiver.receive(PluginMessaging.PROXY, payload.copyOf())
        return true
    }

    private fun occupied(server: String): Boolean = synchronized(lock) { server in players.values }

    private fun occupiedServers(): Set<String> = synchronized(lock) { players.values.toSet() }

    private inner class Endpoint(private val name: String?) : PluginMessaging {
        private val channels = HashMap<String, PluginMessageReceiver>()

        override val isProxy: Boolean get() = name == null

        fun receiverOf(channel: String): PluginMessageReceiver? = synchronized(lock) { channels[channel] }

        override fun open(channel: String, receiver: PluginMessageReceiver): PluginChannel {
            PluginMessaging.requireChannel(channel)
            synchronized(lock) {
                check(channels.putIfAbsent(channel, receiver) == null) { "$channel is already open on ${name ?: "the proxy"}." }
            }
            return Channel(channel, receiver)
        }

        private inner class Channel(override val channel: String, private val receiver: PluginMessageReceiver) : PluginChannel {
            @Volatile
            private var closed = false

            override fun reachable(): Set<String> = when {
                closed -> emptySet()
                name == null -> occupiedServers()
                occupied(name) -> setOf(PluginMessaging.PROXY)
                else -> emptySet()
            }

            override fun send(to: String, payload: ByteArray): Boolean {
                require(payload.size <= PluginMessaging.MAX_PAYLOAD) {
                    "A plugin message carries at most ${PluginMessaging.MAX_PAYLOAD} bytes, not ${payload.size}."
                }
                if (closed || to !in reachable()) return false
                val target = if (name == null) synchronized(lock) { servers[to] } else proxy as Endpoint
                // A channel nobody opened at the other end drops the message, as Paper and Velocity do.
                target?.receiverOf(channel)?.receive(name ?: PluginMessaging.PROXY, payload.copyOf())
                return true
            }

            override fun close() {
                closed = true
                synchronized(lock) { channels.remove(channel, receiver) }
            }
        }
    }
}
