package studio.sculk.paper

import org.bukkit.Bukkit
import org.bukkit.plugin.messaging.PluginMessageListener
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.messaging.PluginChannel
import studio.sculk.messaging.PluginMessageReceiver
import studio.sculk.messaging.PluginMessaging

/**
 * Plugin messaging on a backend. The proxy is reached through any online player, and what arrives
 * on an open channel is delivered whoever sent it: Paper cannot tell the proxy from a client on the
 * same connection. Paper delivers on the thread that handles the player's packets.
 */
@SculkExperimental
public class PaperMessaging internal constructor(private val runtime: PaperRuntime) : PluginMessaging {
    override val isProxy: Boolean get() = false

    override fun open(channel: String, receiver: PluginMessageReceiver): PluginChannel {
        PluginMessaging.requireChannel(channel)
        val messenger = Bukkit.getMessenger()
        check(!messenger.isIncomingChannelRegistered(runtime.plugin, channel)) { "$channel is already open in ${runtime.name}." }
        val listener = PluginMessageListener { _, _, message -> receiver.receive(PluginMessaging.PROXY, message) }
        messenger.registerOutgoingPluginChannel(runtime.plugin, channel)
        messenger.registerIncomingPluginChannel(runtime.plugin, channel, listener)
        val handle = runtime.scope.resources.own(
            SculkHandle.once {
                messenger.unregisterIncomingPluginChannel(runtime.plugin, channel, listener)
                messenger.unregisterOutgoingPluginChannel(runtime.plugin, channel)
            },
        )
        return PaperChannel(channel, handle)
    }

    private inner class PaperChannel(override val channel: String, private val handle: SculkHandle) : PluginChannel {
        @Volatile
        private var closed = false

        override fun reachable(): Set<String> = if (!closed &&
            Bukkit.getOnlinePlayers().isNotEmpty()
        ) {
            setOf(PluginMessaging.PROXY)
        } else {
            emptySet()
        }

        override fun send(to: String, payload: ByteArray): Boolean {
            require(payload.size <= PluginMessaging.MAX_PAYLOAD) {
                "A plugin message carries at most ${PluginMessaging.MAX_PAYLOAD} bytes, not ${payload.size}."
            }
            if (closed || to != PluginMessaging.PROXY) return false
            // Any player will do: the proxy reads the message from whichever connection carries it.
            val carrier = Bukkit.getOnlinePlayers().firstOrNull() ?: return false
            carrier.sendPluginMessage(runtime.plugin, channel, payload)
            return true
        }

        override fun close() {
            closed = true
            runtime.scope.resources.release(handle)
            handle.close()
        }
    }
}
