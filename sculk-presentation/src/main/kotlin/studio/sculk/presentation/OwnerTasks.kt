package studio.sculk.presentation

import org.bukkit.Bukkit
import org.bukkit.entity.Entity
import org.bukkit.plugin.IllegalPluginAccessException
import org.bukkit.plugin.Plugin
import java.util.Collections
import java.util.WeakHashMap

// Plugins already warned that a task was refused while they disabled, so a teardown over many players logs one line.
private val warned: MutableSet<Plugin> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

/**
 * Runs [action] on [entity]'s thread: here when this thread owns it or the server is stopping, otherwise on
 * its scheduler. Sculk closes the runtime inside `onDisable`, when Folia and Canvas refuse the plugin's tasks
 * with [IllegalPluginAccessException]; then [refused] runs here instead, the refusal is logged once, and the
 * caller's loop goes on. Same semantics as `onOwner` in sculk-inventory, so the two can later be unified.
 */
internal fun onOwner(plugin: Plugin, entity: Entity, action: () -> Unit, refused: () -> Unit = {}) {
    if (Bukkit.isOwnedByCurrentRegion(entity) || Bukkit.isStopping()) {
        action()
        return
    }
    scheduleOr(plugin, "${entity.name}'s thread", refused) { entity.scheduler.run(plugin, { action() }, null) }
}

/** As [onOwner], on the global tick: where Canvas requires every scoreboard write. */
internal fun onGlobal(plugin: Plugin, action: () -> Unit, refused: () -> Unit = {}) {
    if (Bukkit.isGlobalTickThread() || Bukkit.isStopping()) {
        action()
        return
    }
    scheduleOr(plugin, "the global tick", refused) { Bukkit.getGlobalRegionScheduler().run(plugin) { action() } }
}

private inline fun scheduleOr(plugin: Plugin, where: String, refused: () -> Unit, start: () -> Unit) {
    try {
        start()
    } catch (disabled: IllegalPluginAccessException) {
        val message = "Could not reach $where while ${plugin.name} disables; cleaning up from here instead: ${disabled.message}"
        if (warned.add(plugin)) plugin.logger.warning(message)
        refused()
    }
}
