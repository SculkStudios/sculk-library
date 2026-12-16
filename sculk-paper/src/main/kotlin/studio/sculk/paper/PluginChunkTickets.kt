package studio.sculk.paper

import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkInternal
import java.lang.ref.WeakReference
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
    // One load of a world, held weakly: a hold left open does not keep an unloaded world in memory. Compared by
    // identity, because a world loaded again keeps its UUID and Bukkit calls the two equal.
    private class Load(world: World) {
        private val id = world.uid
        private val reference = WeakReference(world)

        fun isOf(world: World): Boolean = reference.get() === world

        fun current(): World? = reference.get()?.takeIf { Bukkit.getWorld(id) === it }
    }

    private data class Place(val load: Load, val x: Int, val z: Int)

    // Added: the ticket is there because of these holds, not because the plugin had added one itself.
    private class Hold(var count: Int, var added: Boolean)

    private val lock = Any()
    private val loads = HashMap<UUID, Load>()
    private val holds = HashMap<Place, Hold>()

    /**
     * Keeps chunk [x], [z] of [world] loaded until the returned handle closes. Closing it again does nothing,
     * so every path that ends a hold may close it. The last hold on a chunk removes the ticket, unless the
     * plugin had added it itself before. A hold ends with the load of the world it was taken in: closed after
     * that, it touches no ticket of a world loaded again under the same id. Throws, and holds nothing, when
     * Paper refuses the ticket or [world] was unloaded.
     */
    public fun acquire(world: World, x: Int, z: Int): SculkHandle {
        val place = synchronized(lock) {
            check(Bukkit.getWorld(world.uid) === world) { "World ${world.name} was unloaded." }
            val load = loads[world.uid]?.takeIf { it.isOf(world) } ?: Load(world).also {
                // Worlds made and unloaded by the thousand, such as arena copies, must not pile up here.
                loads.values.removeIf { old -> old.current() == null }
                loads[world.uid] = it
            }
            val place = Place(load, x, z)
            // Asked every time: the plugin may have removed all its tickets, whoever still counts on them.
            val added = world.addPluginChunkTicket(x, z, plugin)
            val hold = holds.getOrPut(place) { Hold(0, false) }
            hold.count++
            if (added) hold.added = true
            place
        }
        return SculkHandle.once { release(place) }
    }

    private fun release(place: Place) {
        synchronized(lock) {
            val hold = holds[place] ?: return
            if (--hold.count > 0) return
            holds.remove(place)
            if (hold.added) place.load.current()?.removePluginChunkTicket(place.x, place.z, plugin)
        }
    }
}
