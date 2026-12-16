package studio.sculk.world

import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.execution.WorldKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One world from its loading to its unloading, with the plugin's tickets in it: the runtime's, or the fake's
 * record. A world loaded again under the same key is another load, with none of the earlier one's tickets.
 */
internal interface WorldLoad {
    val key: WorldKey

    /** Whether this very load is still the world loaded under [key]; any thread. */
    val isLoaded: Boolean

    /**
     * Keeps [chunk] loaded until the handle closes, which any thread may do and which does nothing once the
     * world was unloaded. On the chunk's owner; throws [IllegalStateException] when the world was unloaded.
     */
    fun ticket(chunk: ChunkPosition): SculkHandle

    /** Restores an existing hold if tickets can be cleared outside the ledger. On the chunk's owner. */
    fun renew(chunk: ChunkPosition) {}
}

/** Throws [IllegalStateException] once the world was unloaded, even when one is loaded under its key again. */
internal fun WorldLoad.requireLoaded() = check(isLoaded) { "World $key was unloaded." }

/**
 * Counts the holds tickets and batches have on each chunk. Those on one chunk share one
 * [WorldLoad.ticket], which closes with the last of them.
 */
internal class TicketLedger {
    private class Entry(var holds: Int, val ticket: SculkHandle)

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
                world.renew(chunk)
                entry.holds++
            } else {
                entries[key] = Entry(1, world.ticket(chunk))
            }
        }
    }

    fun release(world: WorldLoad, chunk: ChunkPosition) {
        val key = Key(world, chunk)
        synchronized(lock) {
            val entry = entries[key] ?: return
            if (--entry.holds > 0) return
            entries.remove(key)
            entry.ticket.close()
        }
    }

    /** How many holds each chunk of [world] has. */
    fun holds(world: WorldLoad): Map<ChunkPosition, Int> = synchronized(lock) {
        entries.filterKeys { it.world == world }.entries.associate { (key, entry) -> key.chunk to entry.holds }
    }
}

/**
 * A [ChunkTicket] over a [TicketLedger]: holds each chunk once and releases exactly what it acquired. Closed,
 * it stops being owned by [owner], so tickets taken and closed by the thousand never pile up in a long-lived scope.
 */
internal class LedgerTicket(
    private val load: WorldLoad,
    override val area: ChunkArea,
    private val ledger: TicketLedger,
    private val owner: ResourceScope,
) : ChunkTicket {
    override val world: WorldKey get() = load.key

    private val held = ConcurrentHashMap.newKeySet<ChunkPosition>()
    private val closed = AtomicBoolean()

    override val isHeld: Boolean get() = !closed.get()

    /** Acquires [chunk] unless this ticket already closed; on the chunk's owner. */
    fun acquire(chunk: ChunkPosition) {
        if (closed.get() || chunk in held) return
        ledger.acquire(load, chunk)
        // Listed only once held: a close that met a chunk not yet held would give up another ticket's hold on it.
        if (!held.add(chunk)) return ledger.release(load, chunk)
        // A close that raced the acquire missed this chunk; release it here instead.
        if (closed.get() && held.remove(chunk)) ledger.release(load, chunk)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        owner.release(this)
        held.forEach { chunk -> if (held.remove(chunk)) ledger.release(load, chunk) }
    }

    override fun toString(): String = "ChunkTicket($world $area${if (isHeld) "" else ", closed"})"
}
