package studio.sculk.packet

import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.LazyBlocks
import studio.sculk.packet.spi.PacketKeys
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The [ClientBlocks] of one scope. Its guards on block updates are registered only while it holds
 * a block, so a server where nobody uses client blocks decodes no block packet for it.
 */
internal class BlockStore(private val engine: PacketEngine, private val owner: SculkScope) : ClientBlocks {
    private val lock = Any()
    private val blocks = ConcurrentHashMap<UUID, ConcurrentHashMap<WorldKey, WorldBlocks>>()
    private var guards: List<PacketHandle> = emptyList()

    // Written under lock.
    @Volatile private var closed = false

    internal val isClosed: Boolean get() = closed

    override fun set(viewer: UUID, world: WorldKey, position: BlockPosition, block: PacketBlock) {
        set(viewer, world, mapOf(position to block))
    }

    override fun set(viewer: UUID, world: WorldKey, blocks: Map<BlockPosition, PacketBlock>) {
        if (blocks.isEmpty()) return
        synchronized(lock) {
            check(!closed) { "The client blocks of '${owner.name}' are closed." }
            if (guards.isEmpty()) guards = listOf(guardSingle(), guardMany())
            of(viewer, world).putAll(blocks)
        }
        // A copy: the caller may reuse the map before the viewer's thread gets to it.
        sendAll(viewer, world, blocks.toMap())
    }

    override fun find(viewer: UUID, world: WorldKey, position: BlockPosition): PacketBlock? = blocks[viewer]?.get(world)?.get(position)

    override fun clear(viewer: UUID, world: WorldKey, position: BlockPosition): Boolean {
        synchronized(lock) {
            val here = blocks[viewer]?.get(world) ?: return false
            if (here.remove(position) == null) return false
            if (here.isEmpty) drop(viewer, world)
        }
        engine.restore(viewer, world, listOf(position))
        return true
    }

    override fun clear(viewer: UUID, world: WorldKey) {
        val removed = synchronized(lock) { drop(viewer, world) }?.positions() ?: return
        engine.restore(viewer, world, removed)
    }

    // Under lock, as is every other change, so a block set meanwhile never lands in a map just dropped.
    private fun drop(viewer: UUID, world: WorldKey): WorldBlocks? {
        val worlds = blocks[viewer] ?: return null
        val dropped = worlds.remove(world)
        if (worlds.isEmpty()) blocks.remove(viewer)
        if (blocks.isEmpty()) detach()
        return dropped
    }

    // Under lock: without a block left, no block packet is decoded for this store.
    private fun detach() {
        guards.forEach(PacketHandle::close)
        guards = emptyList()
    }

    fun chunkSent(viewer: UUID, world: WorldKey, chunkX: Int, chunkZ: Int) {
        val here = blocks[viewer]?.get(world)?.chunk(PacketKeys.chunk(chunkX, chunkZ))?.toMap().orEmpty()
        if (here.isNotEmpty()) sendAll(viewer, world, here)
    }

    fun left(viewer: UUID) {
        synchronized(lock) {
            blocks.remove(viewer)
            if (blocks.isEmpty()) detach()
        }
    }

    override fun close() {
        val held = synchronized(lock) {
            if (closed) return
            closed = true
            detach()
            blocks.toMap().also { blocks.clear() }
        }
        held.forEach { (viewer, worlds) -> worlds.forEach { (world, at) -> engine.restore(viewer, world, at.positions()) } }
        engine.forget(this, owner)
    }

    private fun of(viewer: UUID, world: WorldKey) = blocks.computeIfAbsent(viewer) {
        ConcurrentHashMap()
    }.computeIfAbsent(world) { WorldBlocks() }

    private fun sendAll(viewer: UUID, world: WorldKey, changes: Map<BlockPosition, PacketBlock>) = engine.deliver(viewer, world) {
        // Cleared or set to something else while this waited for the viewer's thread: not theirs to see any more.
        val held = changes.filter { (at, block) -> find(viewer, world, at) == block }
        if (held.isEmpty()) return@deliver
        val single = held.entries.singleOrNull()
        val packet = if (single != null) BlockChange(single.key, single.value) else MultiBlockChange(held)
        engine.source.send(viewer, packet, silently = true)
        // Cleared while it was being sent: the real blocks may have arrived first.
        val cleared = held.keys.filter { find(viewer, world, it) == null }
        if (cleared.isNotEmpty()) engine.restore(viewer, world, cleared)
    }

    // Asked on the network thread before a block packet is decoded: only a viewer with client blocks in its chunk.
    private fun holds(viewer: UUID, chunk: Long): Boolean = mine(viewer)?.chunk(chunk) != null

    private fun mine(viewer: UUID): WorldBlocks? {
        val worlds = blocks[viewer] ?: return null
        val world = engine.source.world(viewer) ?: return null
        return worlds[world]
    }

    // The server's own updates at a client block's position are rewritten to the client block.
    private fun guardSingle(): PacketHandle =
        engine.register(PacketType.BLOCK_CHANGE, -1, guard = true, GuardFailure.PASS, Int.MAX_VALUE, ::holds) { event ->
            val mine = mine(event.viewer) ?: return@register
            val change = event.packet
            val block = mine[change.position] ?: return@register
            if (block != change.block) event.packet = BlockChange(change.position, block)
        }

    private fun guardMany(): PacketHandle =
        engine.register(PacketType.MULTI_BLOCK_CHANGE, -1, guard = true, GuardFailure.PASS, Int.MAX_VALUE, ::holds) { event ->
            val mine = mine(event.viewer) ?: return@register
            val changes = event.packet.changes
            // Reads the server's block only where a client block stands; a backend decodes the rest only if asked.
            val overrides = changes.keys.mapNotNull { at -> mine[at]?.takeIf { it != changes[at] }?.let { at to it } }.toMap()
            if (overrides.isNotEmpty()) event.packet = MultiBlockChange(LazyBlocks.overlay(changes, overrides))
        }

    /** One viewer's client blocks in one world, by chunk, so a chunk send reads only its own. */
    private class WorldBlocks {
        private val chunks = ConcurrentHashMap<Long, ConcurrentHashMap<BlockPosition, PacketBlock>>()

        val isEmpty: Boolean get() = chunks.isEmpty()

        fun chunk(key: Long): Map<BlockPosition, PacketBlock>? = chunks[key]

        operator fun get(position: BlockPosition): PacketBlock? = chunks[key(position)]?.get(position)

        fun putAll(blocks: Map<BlockPosition, PacketBlock>) {
            // Inside compute, so a concurrent remove that empties the chunk cannot drop the block.
            blocks.forEach { (at, block) -> chunks.compute(key(at)) { _, here -> (here ?: ConcurrentHashMap()).also { it[at] = block } } }
        }

        fun remove(position: BlockPosition): PacketBlock? {
            var removed: PacketBlock? = null
            chunks.computeIfPresent(key(position)) { _, here ->
                removed = here.remove(position)
                here.ifEmpty { null }
            }
            return removed
        }

        fun positions(): List<BlockPosition> = chunks.values.flatMap { it.keys }

        private fun key(at: BlockPosition) = PacketKeys.chunk(at.chunkX, at.chunkZ)
    }
}
