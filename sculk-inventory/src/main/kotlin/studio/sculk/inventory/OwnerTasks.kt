package studio.sculk.inventory

import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.plugin.IllegalPluginAccessException
import org.bukkit.plugin.Plugin
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level

/**
 * Runs [action] on [player]'s thread: at once when this thread owns the player and [later] is false,
 * otherwise on the player's next tick. [settled] runs exactly once, after [action] ran or once it
 * never will: the player left, or the platform refused the task because [plugin] is disabling, in
 * which case [refused] runs here instead.
 */
internal fun onOwner(
    plugin: Plugin,
    player: Player,
    later: Boolean,
    action: () -> Unit,
    refused: () -> Unit = {},
    settled: () -> Unit = {},
) {
    val once = AtomicBoolean()
    val settle = { if (once.compareAndSet(false, true)) settled() }
    if (!later && Bukkit.isOwnedByCurrentRegion(player)) {
        try {
            action()
        } finally {
            settle()
        }
        return
    }
    val scheduled = try {
        player.scheduler.run(plugin, {
            try {
                action()
            } finally {
                settle()
            }
        }, settle)
    } catch (disabled: IllegalPluginAccessException) {
        // Folia and Canvas refuse tasks from a plugin that is disabling, as Sculk's teardown runs then.
        plugin.logger.log(Level.WARNING, "Could not reach ${player.name}'s thread while ${plugin.name} disables", disabled)
        try {
            refused()
        } finally {
            settle()
        }
        return
    }
    if (scheduled == null) settle()
}
