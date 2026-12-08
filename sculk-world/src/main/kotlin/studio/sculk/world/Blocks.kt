package studio.sculk.world

import io.papermc.paper.registry.RegistryKey
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Directional
import org.bukkit.block.data.Waterlogged
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.RegistryNames

/**
 * Block states from configuration text, and the state helpers plugins reach for most: crop age and
 * ripeness, waterlogging and facing. Every helper returns a new [BlockData] and never touches a
 * world, so any thread may call them; placing the result is a world edit with its own thread rules.
 */
@SculkExperimental
public object Blocks {
    private val names: RegistryNames by lazy(LazyThreadSafetyMode.PUBLICATION) {
        RegistryNames.of(RegistryKey.BLOCK.key(), Material.entries.filter { it.isBlock && !it.isLegacy }.map { it.key })
    }

    /**
     * The block state [text] describes: a block name, then optionally its properties in brackets, as
     * `/setblock` writes them: `stone`, `minecraft:oak_log[axis=y]`, `WHEAT[age=7]`, `Oak Stairs`.
     * Names are read as `Registries.parse` reads them, so Bukkit constants and pre-1.13 names work and
     * a misspelt one fails with suggestions. An [SculkFailure.InvalidInput] for a property or value
     * the block does not have. Builds block data, so a server must be running; any thread.
     */
    public fun parse(text: String): SculkResult<BlockData> {
        val trimmed = text.trim()
        val name = trimmed.substringBefore('[')
        val properties = trimmed.substring(name.length)
        val key = when (val resolved = names.resolve(name)) {
            is SculkResult.Success -> resolved.value
            is SculkFailure -> return resolved
        }
        return try {
            SculkResult.success(Bukkit.createBlockData(key.asString() + properties.lowercase()))
        } catch (invalid: IllegalArgumentException) {
            SculkFailure.InvalidInput(
                "block '$trimmed'",
                "a block with properties it has, such as oak_log[axis=y]",
                "'$properties'",
                invalid.message,
            )
        }
    }

    /** [block] as [parse] reads it back, such as `minecraft:wheat[age=7]`. */
    public fun write(block: BlockData): String = block.asString
}

/** This crop's or plant's growth stage, or null when the block does not grow in stages. */
@SculkExperimental
public val BlockData.ageOrNull: Int? get() = (this as? Ageable)?.age

/** Whether this crop or plant has reached its last growth stage; false for blocks that do not grow in stages. */
@SculkExperimental
public val BlockData.isRipe: Boolean get() = (this as? Ageable)?.let { it.age >= it.maximumAge } ?: false

/**
 * A copy of this block at growth stage [age]. Throws [IllegalArgumentException] when the block does
 * not grow in stages or [age] is not between 0 and its maximum.
 */
@SculkExperimental
public fun BlockData.withAge(age: Int): BlockData {
    val copy = requireNotNull(clone() as? Ageable) { "$material does not grow in stages" }
    require(age in 0..copy.maximumAge) { "$material grows from age 0 to ${copy.maximumAge}, not $age" }
    copy.age = age
    return copy
}

/** A copy of this crop or plant at its last growth stage; see [withAge]. */
@SculkExperimental
public fun BlockData.ripened(): BlockData = withAge(requireNotNull(this as? Ageable) { "$material does not grow in stages" }.maximumAge)

/** Whether this block holds water, or null when it cannot. */
@SculkExperimental
public val BlockData.waterloggedOrNull: Boolean? get() = (this as? Waterlogged)?.isWaterlogged

/** A copy of this block holding water or not. Throws [IllegalArgumentException] when the block cannot hold water. */
@SculkExperimental
public fun BlockData.withWaterlogged(waterlogged: Boolean): BlockData {
    val copy = requireNotNull(clone() as? Waterlogged) { "$material cannot hold water" }
    copy.isWaterlogged = waterlogged
    return copy
}

/** The way this block faces, or null when it has no facing. */
@SculkExperimental
public val BlockData.facingOrNull: BlockFace? get() = (this as? Directional)?.facing

/**
 * A copy of this block facing [face]. Throws [IllegalArgumentException] when the block has no facing
 * or cannot face that way (a furnace never faces up).
 */
@SculkExperimental
public fun BlockData.withFacing(face: BlockFace): BlockData {
    val copy = requireNotNull(clone() as? Directional) { "$material has no facing" }
    require(face in copy.faces) { "$material faces ${copy.faces.joinToString()}, not $face" }
    copy.facing = face
    return copy
}
