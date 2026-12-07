package studio.sculk.messaging

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental

/**
 * Plugin messaging between a proxy and its backend servers. Every message rides on some player's
 * connection, so a backend reaches its proxy only while a player is on it, and a proxy reaches a
 * backend only while a player is connected to that backend. Nothing is queued for later.
 *
 * Implemented by each platform runtime; the channels a plugin opens close with its plugin scope.
 */
@SculkExperimental
public interface PluginMessaging {
    /** True on a proxy, whose peers are its backends by server name; false on a backend, whose only peer is [PROXY]. */
    public val isProxy: Boolean

    /**
     * Opens [channel], a lower-case namespaced key such as `sculk:net`, and hands what arrives on it
     * to [receiver]. On a proxy only what a backend sent is delivered: a message a client sends on an
     * open channel is dropped there and never forwarded. A backend cannot tell its proxy from a
     * client on the same connection, so its receiver gets both and must authenticate what it reads.
     *
     * Throws [IllegalArgumentException] for a malformed or reserved channel and
     * [IllegalStateException] when this plugin already has [channel] open. Call it from the plugin's
     * enabling thread or any thread after; the platform registers the channel where it must.
     */
    public fun open(channel: String, receiver: PluginMessageReceiver): PluginChannel

    @SculkExperimental
    public companion object {
        /** The name a backend gives its proxy. */
        public const val PROXY: String = "proxy"

        /** The largest payload every hop accepts: a proxy refuses more towards a backend. */
        public const val MAX_PAYLOAD: Int = 32_767

        private val CHANNEL = Regex("""[a-z0-9_.-]+:[a-z0-9/._-]+""")

        /** Throws [IllegalArgumentException] unless [channel] is a namespaced key outside `minecraft:`. */
        public fun requireChannel(channel: String) {
            require(CHANNEL.matches(channel) && channel.length <= 64) {
                "A channel is a lower-case namespaced key such as sculk:net, not '$channel'."
            }
            require(!channel.startsWith("minecraft:")) { "The minecraft namespace is reserved; '$channel' cannot be opened." }
        }
    }
}

/** Receives what arrives on an open channel. */
@SculkExperimental
public fun interface PluginMessageReceiver {
    /**
     * [payload] arrived from [from]: a backend's server name on a proxy, [PluginMessaging.PROXY] on
     * a backend. Runs on the thread that read it (a network thread on a proxy, the player's owning
     * thread on a backend), so it must not block. [payload] is the receiver's to keep.
     */
    public fun receive(from: String, payload: ByteArray)
}

/** An open plugin channel. Closing it unregisters the channel; every member may be called from any thread. */
@SculkExperimental
public interface PluginChannel : SculkHandle {
    public val channel: String

    /** The peers a message can reach now: on a backend [PluginMessaging.PROXY] while a player is online, on a proxy every backend a player is connected to. */
    public fun reachable(): Set<String>

    /**
     * Sends [payload] to [to] on a player's connection. False when no player can carry it, when [to]
     * is unknown, or after [close]; nothing is queued. Throws [IllegalArgumentException] above
     * [PluginMessaging.MAX_PAYLOAD] bytes.
     */
    public fun send(to: String, payload: ByteArray): Boolean
}
