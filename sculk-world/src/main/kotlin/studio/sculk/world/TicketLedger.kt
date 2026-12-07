package studio.sculk.world

import studio.sculk.execution.WorldKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Where plugin chunk tickets live: Bukkit's per-plugin tickets, or the fake's record. */
internal interface TicketStore {
    /** Adds the plugin's ticket on [chunk]; false when the plugin already had one there. On the chunk's owner. */
    fun add(world: WorldKey, chunk: ChunkPosition): Boolean

    /** Removes the plugin's ticket on [chunk]; any thread. */
    fun remove(world: WorldKey, chunk: ChunkPosition)
}

/**
 * Counts Sculk's holds on each chunk for one plugin. Bukkit keeps one ticket per plugin and chunk,
 * not a count, so two holds on one chunk share a ticket, which is removed with the last hold. A
 * ticket the plugin already had before Sculk's first hold is never removed by Sculk.
 */
internal class TicketLedger(private val store: TicketStore) {
    private class Entry(var holds: Int, val added: Boolean)

    private data class Key(val world: WorldKey, val chunk: ChunkPosition)

    private val lock = Any()
    private val entries = HashMap<Key, Entry>()

    fun acquire(world: WorldKey, chunk: ChunkPosition) {
        val key = Key(world, chunk)
        synchronized(lock) {
            val entry = entries[key]
            if (entry != null) {
                entry.holds++
            } else {
                entries[key] = Entry(1, store.add(world, chunk))
            }
        }
    }

    fun release(world: WorldKey, chunk: ChunkPosition) {
        val key = Key(world, chunk)
        synchronized(lock) {
            val entry = entries[key] ?: return
            if (--entry.holds > 0) return
            entries.remove(key)
            if (entry.added) store.remove(world, chunk)
        }
    }

    /** How many holds each chunk of [world] has. */
    fun holds(world: WorldKey): Map<ChunkPosition, Int> = synchronized(lock) {
        entries.filterKeys { it.world == world }.entries.associate { (key, entry) -> key.chunk to entry.holds }
    }
}

/** A [ChunkTicket] over a [TicketLedger]: holds each chunk once and releases exactly what it acquired. */
internal class LedgerTicket(override val world: WorldKey, override val area: ChunkArea, private val ledger: TicketLedger) : ChunkTicket {
    private val held = ConcurrentHashMap.newKeySet<ChunkPosition>()
    private val closed = AtomicBoolean()

    override val isHeld: Boolean get() = !closed.get()

    /** Acquires [chunk] unless this ticket already closed; on the chunk's owner. */
    fun acquire(chunk: ChunkPosition) {
        if (closed.get() || !held.add(chunk)) return
        ledger.acquire(world, chunk)
        // A close that raced the acquire missed this chunk; release it here instead.
        if (closed.get() && held.remove(chunk)) ledger.release(world, chunk)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        held.toList().forEach { chunk -> if (held.remove(chunk)) ledger.release(world, chunk) }
    }

    override fun toString(): String = "ChunkTicket($world $area${if (isHeld) "" else ", closed"})"
}
