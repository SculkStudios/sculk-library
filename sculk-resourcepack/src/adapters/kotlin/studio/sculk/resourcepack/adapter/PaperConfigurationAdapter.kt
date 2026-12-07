package studio.sculk.resourcepack.adapter

import io.papermc.paper.connection.PlayerConfigurationConnection
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.EventExecutor
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.resourcepack.ConfigurationAdapter
import studio.sculk.resourcepack.ConfiguringConnection
import java.util.UUID

/** Paper 1.21.7 and later: packs sent and awaited in `AsyncPlayerConnectionConfigureEvent`. Instantiated by name only. */
internal class PaperConfigurationAdapter : ConfigurationAdapter {
    override fun install(plugin: Plugin, handler: (ConfiguringConnection) -> Unit): SculkHandle {
        val listener = object : Listener {}
        val executor = EventExecutor { _, event ->
            if (event is AsyncPlayerConnectionConfigureEvent) handler(Connection(event.connection))
        }
        plugin.server.pluginManager.registerEvent(
            AsyncPlayerConnectionConfigureEvent::class.java,
            listener,
            EventPriority.NORMAL,
            executor,
            plugin,
            false,
        )
        return SculkHandle.once { HandlerList.unregisterAll(listener) }
    }

    private class Connection(private val connection: PlayerConfigurationConnection) : ConfiguringConnection {
        override val playerId: UUID? get() = connection.profile.id
        override val playerName: String? get() = connection.profile.name
        override val audience: Audience get() = connection.audience
        override val isConnected: Boolean get() = connection.isConnected

        override fun disconnect(reason: Component) = connection.disconnect(reason)
    }
}
