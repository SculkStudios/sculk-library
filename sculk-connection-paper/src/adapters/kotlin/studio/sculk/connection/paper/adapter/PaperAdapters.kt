package studio.sculk.connection.paper.adapter

import io.papermc.paper.connection.PlayerConfigurationConnection
import io.papermc.paper.connection.PlayerGameConnection
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent
import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.AsyncPlayerPreLoginEvent
import org.bukkit.event.player.PlayerLinksSendEvent
import org.bukkit.plugin.EventExecutor
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.connection.paper.ConfigurationConnection
import studio.sculk.connection.paper.ConfigurationHookAdapter
import studio.sculk.connection.paper.LinksAdapter
import studio.sculk.connection.paper.LoginCookieAdapter
import studio.sculk.connection.paper.SpawnAdapter
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Paper 1.21.7 and later: cookies read through the login connection. Instantiated by name only. */
internal class PaperLoginCookieAdapter : LoginCookieAdapter {
    override fun retrieve(event: AsyncPlayerPreLoginEvent, key: NamespacedKey): CompletableFuture<ByteArray?> =
        event.connection.retrieveCookie(key).thenApply { it }
}

/** Paper 1.21.7 and later: `AsyncPlayerConnectionConfigureEvent`. Instantiated by name only. */
internal class PaperConfigurationHookAdapter(private val brand: Boolean) : ConfigurationHookAdapter {
    override fun install(plugin: Plugin, handler: (ConfigurationConnection) -> Unit): SculkHandle {
        val listener = object : Listener {}
        val executor = EventExecutor { _, event ->
            if (event is AsyncPlayerConnectionConfigureEvent) handler(Connection(event.connection, brand))
        }
        plugin.server.pluginManager.registerEvent(
            AsyncPlayerConnectionConfigureEvent::class.java,
            listener,
            EventPriority.HIGH,
            executor,
            plugin,
            false,
        )
        return SculkHandle.once { HandlerList.unregisterAll(listener) }
    }

    private class Connection(private val connection: PlayerConfigurationConnection, private val brand: Boolean) : ConfigurationConnection {
        override val playerId: UUID? get() = connection.profile.id
        override val playerName: String? get() = connection.profile.name
        override val audience: Audience get() = connection.audience
        override val isConnected: Boolean get() = connection.isConnected
        override val clientBrand: String? get() = if (brand) connection.clientBrandName else null

        override fun disconnect(reason: Component) = connection.disconnect(reason)

        override fun retrieveCookie(key: NamespacedKey): CompletableFuture<ByteArray?> = connection.retrieveCookie(key).thenApply { it }

        override fun storeCookie(key: NamespacedKey, value: ByteArray) = connection.storeCookie(key, value)
    }
}

/** Paper 1.21.9 and later: `AsyncPlayerSpawnLocationEvent`, fired while configuring. Instantiated by name only. */
internal class PaperSpawnAdapter : SpawnAdapter {
    override fun install(plugin: Plugin, handler: (UUID?, String?, Location, Boolean) -> Location?): SculkHandle {
        val listener = object : Listener {}
        val executor = EventExecutor { _, event ->
            if (event is AsyncPlayerSpawnLocationEvent) {
                val profile = event.connection.profile
                handler(profile.id, profile.name, event.spawnLocation, event.isNewPlayer)?.let(event::setSpawnLocation)
            }
        }
        plugin.server.pluginManager.registerEvent(
            AsyncPlayerSpawnLocationEvent::class.java,
            listener,
            EventPriority.NORMAL,
            executor,
            plugin,
            false,
        )
        return SculkHandle.once { HandlerList.unregisterAll(listener) }
    }
}

/** Paper 1.21.7 and later: `PlayerLinksSendEvent` carries a connection instead of a player. Instantiated by name only. */
internal class PaperLinksAdapter : LinksAdapter {
    override fun playerId(event: Event): UUID? {
        val connection = (event as? PlayerLinksSendEvent)?.connection ?: return null
        return when (connection) {
            is PlayerConfigurationConnection -> connection.profile.id
            is PlayerGameConnection -> connection.player.uniqueId
            else -> null
        }
    }
}
