package studio.sculk.packet

import studio.sculk.execution.WorldKey
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The [ClientBlocks] of one scope. Its guards on block updates are registered only while it holds
 * a block, so a server where nobody uses client blocks decodes no block packet for it.
 */
internal class BlockStore(private val engine: PacketEngine, private val name: String) : ClientBlocks {
    private val lock = Any()
    private val blocks = ConcurrentHashMap<UUID, ConcurrentHashMap<WorldKey, ConcurrentHashMap<BlockPosition, PacketBlock>>>()
    private var guards: List<PacketHandle> = emptyList()
    private var closed = false

    override fun set(viewer: UUID, world: WorldKey, position: BlockPosition, block: PacketBlock) {
        set(viewer, world, mapOf(position to block))
    }

    override fun set(viewer: UUID, world: WorldKey, blocks: Map<BlockPosition, PacketBlock>) {
        if (blocks.isEmpty()) return
        synchronized(lock) {
            check(!closed) { "The client blocks of '$name' are closed." }
            if (guards.isEmpty()) guards = listOf(guardSingle(), guardMany())
        }
        of(viewer, world).putAll(blocks)
        if (engine.source.world(viewer) == world) sendAll(viewer, blocks)
    }

    override fun get(viewer: UUID, world: WorldKey, position: BlockPosition): PacketBlock? = blocks[viewer]?.get(world)?.get(position)

    override fun clear(viewer: UUID, world: WorldKey, position: BlockPosition): Boolean {
        if (blocks[viewer]?.get(world)?.remove(position) == null) return false
        engine.source.resendBlocks(viewer, world, listOf(position))
        return true
    }

    override fun clear(viewer: UUID, world: WorldKey) {
        val removed = blocks[viewer]?.remove(world) ?: return
        if (removed.isNotEmpty()) engine.source.resendBlocks(viewer, world, removed.keys.toList())
    }

    fun chunkSent(viewer: UUID, world: WorldKey, chunkX: Int, chunkZ: Int) {
        val here = blocks[viewer]?.get(world)?.filterKeys { it.chunkX == chunkX && it.chunkZ == chunkZ }.orEmpty()
        if (here.isNotEmpty()) sendAll(viewer, here)
    }

    fun left(viewer: UUID) {
        blocks.remove(viewer)
    }

    override fun close() {
        val held = synchronized(lock) {
            if (closed) return
            closed = true
            guards.forEach(PacketHandle::close)
            guards = emptyList()
            blocks.toMap().also { blocks.clear() }
        }
        held.forEach { (viewer, worlds) -> worlds.forEach { (world, at) -> engine.source.resendBlocks(viewer, world, at.keys.toList()) } }
        engine.forget(this)
    }

    private fun of(viewer: UUID, world: WorldKey) = blocks.computeIfAbsent(viewer) {
        ConcurrentHashMap()
    }.computeIfAbsent(world) { ConcurrentHashMap() }

    private fun sendAll(viewer: UUID, changes: Map<BlockPosition, PacketBlock>) {
        val single = changes.entries.singleOrNull()
        val packet = if (single != null) BlockChange(single.key, single.value) else MultiBlockChange(changes)
        engine.source.send(viewer, packet, silently = true)
    }

    private fun mine(viewer: UUID): Map<BlockPosition, PacketBlock>? {
        val worlds = blocks[viewer] ?: return null
        val world = engine.source.world(viewer) ?: return null
        return worlds[world]
    }

    // The server's own updates at a client block's position are rewritten to the client block.
    private fun guardSingle(): PacketHandle =
        engine.register(PacketType.BLOCK_CHANGE, -1, guard = true, GuardFailure.PASS, Int.MAX_VALUE) { event ->
            val mine = mine(event.viewer) ?: return@register
            val change = event.packet
            val block = mine[change.position] ?: return@register
            if (block != change.block) event.packet = BlockChange(change.position, block)
        }

    private fun guardMany(): PacketHandle =
        engine.register(PacketType.MULTI_BLOCK_CHANGE, -1, guard = true, GuardFailure.PASS, Int.MAX_VALUE) { event ->
            val mine = mine(event.viewer) ?: return@register
            val changes = event.packet.changes
            if (changes.keys.none(mine::containsKey)) return@register
            event.packet = MultiBlockChange(changes.mapValues { (at, block) -> mine[at] ?: block })
        }
}
