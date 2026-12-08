package studio.sculk.paper.adapter

import io.papermc.paper.connection.PlayerGameConnection
import io.papermc.paper.event.player.PlayerCustomClickEvent
import net.kyori.adventure.key.Key
import net.kyori.adventure.nbt.api.BinaryTagHolder
import net.kyori.adventure.text.event.ClickEvent
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import studio.sculk.paper.CustomClickAdapter

/** Paper 1.21.7 and later. Instantiated by name only, after a probe found custom clicks. */
internal class PaperCustomClicks : CustomClickAdapter {
    override fun click(key: Key): Any = ClickEvent.custom(key, EMPTY)

    override fun listen(plugin: Plugin, handler: (Player, Key) -> Unit): AutoCloseable {
        val listener = object : Listener {
            @EventHandler
            fun onClick(event: PlayerCustomClickEvent) {
                // Clicks during configuration have no player to answer for.
                val player = (event.commonConnection as? PlayerGameConnection)?.player ?: return
                handler(player, event.identifier)
            }
        }
        plugin.server.pluginManager.registerEvents(listener, plugin)
        return AutoCloseable { HandlerList.unregisterAll(listener) }
    }

    private companion object {
        val EMPTY: BinaryTagHolder = BinaryTagHolder.binaryTagHolder("{}")
    }
}
