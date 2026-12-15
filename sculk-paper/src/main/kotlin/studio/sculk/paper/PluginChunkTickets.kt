package studio.sculk.paper

import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkInternal
import java.util.UUID

/**
 * Counts who keeps a chunk loaded with [plugin]'s ticket, for Sculk's own modules. Paper keeps one
 * ticket per chunk and plugin however often it is added, and one removal ends it for everyone, so every
 * module of a runtime holds its chunks through the runtime's one instance, [PaperRuntime.chunkTickets].
 *
 * Thread-safe, from any thread: Paper's ticket calls check no thread and lock their own store.
 */
@SculkInternal
public class PluginChunkTickets(private val plugin: Plugin) {
    private data class Place(val world: UUID, val x: Int, val z: Int)

    // Added: the ticket is there because of these holds, not because the plugin had added one itself.
    private class Hold(var count: Int, var added: Boolean)

    private val lock = Any()
    private val holds = HashMap<Place, Hold>()

    /**
     * Keeps chunk [x], [z] of [world] loaded until the returned handle closes. Closing it again does nothing,
     * so every path that ends a hold may close it. The last hold on a chunk removes the ticket, unless the
     * plugin had added it itself before or the world is no longer loaded. When Paper refuses the ticket this
     * throws, and holds nothing.
     */
    public fun acquire(world: World, x: Int, z: Int): SculkHandle {
        val place = Place(world.uid, x, z)
        synchronized(lock) {
            // Asked every time: a world unloaded and loaded again has lost its tickets, whoever still counts on them.
            val added = world.addPluginChunkTicket(x, z, plugin)
            val hold = holds.getOrPut(place) { Hold(0, false) }
            hold.count++
            if (added) hold.added = true
        }
        return SculkHandle.once { release(place) }
    }

    private fun release(place: Place) {
        synchronized(lock) {
            val hold = holds[place] ?: return
            if (--hold.count > 0) return
            holds.remove(place)
            if (hold.added) Bukkit.getWorld(place.world)?.removePluginChunkTicket(place.x, place.z, plugin)
        }
    }
}
