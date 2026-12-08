package studio.sculk.packet.spi

import studio.sculk.annotation.SculkInternal
import studio.sculk.packet.BlockChange
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.InteractEntity
import studio.sculk.packet.MultiBlockChange
import studio.sculk.packet.Packet
import studio.sculk.packet.PacketBlock
import studio.sculk.packet.SpawnEntity
import studio.sculk.packet.TeleportEntity

/**
 * The key [PacketSink.interested] takes, read from a packet before the rest of it is decoded: the
 * entity id of a packet about one entity, and the chunk of a block packet. Not API.
 */
@SculkInternal
public object PacketKeys {
    /** The key of a block packet in chunk [chunkX], [chunkZ]. */
    public fun chunk(chunkX: Int, chunkZ: Int): Long = (chunkX.toLong() shl 32) or (chunkZ.toLong() and 0xFFFFFFFFL)

    /** The key of a packet about entity [entityId]. */
    public fun entity(entityId: Int): Long = entityId.toLong()

    /** The key of a block packet at [packed], a position as the protocol packs it: x, z and y in 26, 26 and 12 bits. */
    public fun block(packed: Long): Long = chunk((packed shr 38).toInt() shr 4, (packed shl 26 shr 38).toInt() shr 4)

    /** The key of a block packet about the chunk section [packed], as the protocol packs it: x, z and y in 22, 22 and 20 bits. */
    public fun section(packed: Long): Long = chunk((packed shr 42).toInt(), (packed shl 22 shr 42).toInt())

    /** No key: [PacketSink.interested] is not asked. Never the key of a real packet, as no chunk lies at x -2^31. */
    public const val NONE: Long = Long.MIN_VALUE

    /** [packet]'s key, or null for a type that has none, such as a destroy naming many entities. */
    public fun of(packet: Packet): Long? = when (packet) {
        is BlockChange -> chunk(packet.position.chunkX, packet.position.chunkZ)
        is MultiBlockChange -> packet.changes.keys.first().let { chunk(it.chunkX, it.chunkZ) }
        is EntityMetadata -> entity(packet.entityId)
        is SpawnEntity -> entity(packet.entityId)
        is TeleportEntity -> entity(packet.entityId)
        is InteractEntity -> entity(packet.entityId)
        else -> null
    }
}

/**
 * Block maps for multi-block changes whose blocks a backend converts only when read: converting a block
 * state to its string is the costly part of decoding one, and most handlers look at positions only. Not API.
 */
@SculkInternal
public object LazyBlocks {
    /** [positions], whose block at index i is [decode] of i, decoded once and only when read. */
    public fun of(positions: List<BlockPosition>, decode: (Int) -> PacketBlock): Map<BlockPosition, PacketBlock> =
        Decoded(positions, decode)

    /** [base] with [overrides] in its place where given, reading nothing of [base] it hides. */
    public fun overlay(base: Map<BlockPosition, PacketBlock>, overrides: Map<BlockPosition, PacketBlock>): Map<BlockPosition, PacketBlock> =
        Overlay(base, overrides)

    /**
     * The blocks of [replacement] that a backend must write over [original], the packet it decoded:
     * only the overrides of an [overlay] of the original's map, or every block that differs otherwise.
     */
    public fun changed(original: MultiBlockChange, replacement: MultiBlockChange): Map<BlockPosition, PacketBlock> {
        val changes = replacement.changes
        if (changes is Overlay && changes.base === original.changes) return changes.overrides
        return changes.filter { (at, block) -> original.changes[at] != block }
    }

    private class Decoded(private val positions: List<BlockPosition>, private val decode: (Int) -> PacketBlock) :
        AbstractMap<BlockPosition, PacketBlock>() {
        private val index: Map<BlockPosition, Int> = positions.withIndex().associate { (i, at) -> at to i }
        private val blocks = arrayOfNulls<PacketBlock>(positions.size)

        override val keys: Set<BlockPosition> get() = index.keys

        override val size: Int get() = positions.size

        override fun containsKey(key: BlockPosition): Boolean = key in index

        override fun get(key: BlockPosition): PacketBlock? = index[key]?.let(::block)

        override val entries: Set<Map.Entry<BlockPosition, PacketBlock>>
            get() = positions.indices.mapTo(LinkedHashSet()) { i -> java.util.AbstractMap.SimpleImmutableEntry(positions[i], block(i)) }

        // Network threads read one packet's map one at a time; a race decodes a block twice, to the same value.
        private fun block(i: Int): PacketBlock = blocks[i] ?: decode(i).also { blocks[i] = it }
    }

    private class Overlay(val base: Map<BlockPosition, PacketBlock>, val overrides: Map<BlockPosition, PacketBlock>) :
        AbstractMap<BlockPosition, PacketBlock>() {
        override val keys: Set<BlockPosition> get() = base.keys

        override val size: Int get() = base.size

        override fun containsKey(key: BlockPosition): Boolean = base.containsKey(key)

        override fun get(key: BlockPosition): PacketBlock? = overrides[key] ?: base[key]

        override val entries: Set<Map.Entry<BlockPosition, PacketBlock>>
            get() = base.keys.mapTo(LinkedHashSet()) { at -> java.util.AbstractMap.SimpleImmutableEntry(at, getValue(at)) }
    }
}
