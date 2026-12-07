package studio.sculk.velocity

import com.velocitypowered.api.event.EventHandler
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.connection.PluginMessageEvent
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.messaging.PluginChannel
import studio.sculk.messaging.PluginMessageReceiver
import studio.sculk.messaging.PluginMessaging
import java.util.concurrent.ConcurrentHashMap

/**
 * Plugin messaging on a proxy. A backend is reached through any player connected to it. On an open
 * channel the proxy consumes every message: a backend's is delivered with the backend's server
 * name, a client's is dropped, and neither is forwarded. Velocity delivers on a network thread.
 */
@SculkExperimental
public class VelocityMessaging internal constructor(private val runtime: VelocityRuntime) : PluginMessaging {
    private val open = ConcurrentHashMap.newKeySet<String>()

    override val isProxy: Boolean get() = true

    override fun open(channel: String, receiver: PluginMessageReceiver): PluginChannel {
        PluginMessaging.requireChannel(channel)
        check(open.add(channel)) { "$channel is already open in ${runtime.name}." }
        val identifier = MinecraftChannelIdentifier.from(channel)
        val proxy = runtime.proxy
        val handler = object : EventHandler<PluginMessageEvent> {
            override fun execute(event: PluginMessageEvent) {
                if (event.identifier != identifier) return
                // Handled before the source is known: a client's frame must never reach a backend.
                event.result = PluginMessageEvent.ForwardResult.handled()
                val source = event.source as? ServerConnection ?: return
                receiver.receive(source.serverInfo.name, event.data)
            }

            override fun executeAsync(event: PluginMessageEvent): EventTask? {
                execute(event)
                return null
            }
        }
        val plugin = runtime.container.instance.orElseThrow { IllegalStateException("${runtime.name} has no instance yet.") }
        proxy.channelRegistrar.register(identifier)
        // First of every handler, so no other plugin sees or forwards the frame before it is consumed.
        proxy.eventManager.register(plugin, PluginMessageEvent::class.java, Short.MAX_VALUE, handler)
        val handle = runtime.scope.resources.own(
            SculkHandle.once {
                proxy.eventManager.unregister(plugin, handler)
                proxy.channelRegistrar.unregister(identifier)
                open.remove(channel)
            },
        )
        return VelocityChannel(channel, identifier, handle)
    }

    private inner class VelocityChannel(
        override val channel: String,
        private val identifier: MinecraftChannelIdentifier,
        private val handle: SculkHandle,
    ) : PluginChannel {
        @Volatile
        private var closed = false

        override fun reachable(): Set<String> = if (closed) {
            emptySet()
        } else {
            runtime.proxy.allServers.filter {
                it.playersConnected.isNotEmpty()
            }.map { it.serverInfo.name }.toSet()
        }

        override fun send(to: String, payload: ByteArray): Boolean {
            require(payload.size <= PluginMessaging.MAX_PAYLOAD) {
                "A plugin message carries at most ${PluginMessaging.MAX_PAYLOAD} bytes, not ${payload.size}."
            }
            if (closed) return false
            val server = runtime.proxy.getServer(to).orElse(null) ?: return false
            return server.sendPluginMessage(identifier, payload)
        }

        override fun close() {
            closed = true
            runtime.scope.resources.release(handle)
            handle.close()
        }
    }
}
