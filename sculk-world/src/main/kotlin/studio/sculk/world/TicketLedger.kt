package studio.sculk.world

import studio.sculk.execution.WorldKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One world from its loading to its unloading, with the plugin's tickets in it: Bukkit's, or the fake's
 * record. A world loaded again under the same key is another load, with none of the earlier one's tickets.
 */
internal interface WorldLoad {
    val key: WorldKey

    /** Whether this very load is still the world loaded under [key]; any thread. */
    val isLoaded: Boolean

    /** Adds the plugin's ticket on [chunk]; false when the plugin already had one there. On the chunk's owner. */
    fun addTicket(chunk: ChunkPosition): Boolean

    /** Removes the plugin's ticket on [chunk], and nothing once the world was unloaded; any thread. */
    fun removeTicket(chunk: ChunkPosition)
}

/** Throws [IllegalStateException] once the world was unloaded, even when one is loaded under its key again. */
internal fun WorldLoad.requireLoaded() = check(isLoaded) { "World $key was unloaded." }

/**
 * Counts Sculk's holds on each chunk for one plugin. Bukkit keeps one ticket per plugin and chunk,
 * not a count, so two holds on one chunk share a ticket, which is removed with the last hold. A
 * ticket the plugin already had before Sculk's first hold is never removed by Sculk.
 */
internal class TicketLedger {
    private class Entry(var holds: Int, val added: Boolean)

    private data class Key(val world: WorldLoad, val chunk: ChunkPosition)

    private val lock = Any()
    private val entries = HashMap<Key, Entry>()

    /** Holds [chunk]; throws [IllegalStateException] when [world] was unloaded. */
    fun acquire(world: WorldLoad, chunk: ChunkPosition) {
        world.requireLoaded()
        val key = Key(world, chunk)
        synchronized(lock) {
            val entry = entries[key]
            if (entry != null) {
                entry.holds++
            } else {
                entries[key] = Entry(1, world.addTicket(chunk))
            }
        }
    }

    fun release(world: WorldLoad, chunk: ChunkPosition) {
        val key = Key(world, chunk)
        synchronized(lock) {
            val entry = entries[key] ?: return
            if (--entry.holds > 0) return
            entries.remove(key)
            if (entry.added) world.removeTicket(chunk)
        }
    }

    /** How many holds each chunk of [world] has. */
    fun holds(world: WorldLoad): Map<ChunkPosition, Int> = synchronized(lock) {
        entries.filterKeys { it.world == world }.entries.associate { (key, entry) -> key.chunk to entry.holds }
    }
}

/** A [ChunkTicket] over a [TicketLedger]: holds each chunk once and releases exactly what it acquired. */
internal class LedgerTicket(private val load: WorldLoad, override val area: ChunkArea, private val ledger: TicketLedger) : ChunkTicket {
    override val world: WorldKey get() = load.key

    private val held = ConcurrentHashMap.newKeySet<ChunkPosition>()
    private val closed = AtomicBoolean()

    override val isHeld: Boolean get() = !closed.get()

    /** Acquires [chunk] unless this ticket already closed; on the chunk's owner. */
    fun acquire(chunk: ChunkPosition) {
        if (closed.get() || !held.add(chunk)) return
        ledger.acquire(load, chunk)
        // A close that raced the acquire missed this chunk; release it here instead.
        if (closed.get() && held.remove(chunk)) ledger.release(load, chunk)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        held.toList().forEach { chunk -> if (held.remove(chunk)) ledger.release(load, chunk) }
    }

    override fun toString(): String = "ChunkTicket($world $area${if (isHeld) "" else ", closed"})"
}
