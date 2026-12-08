package studio.sculk.command.paper

import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.argument.ArgumentTypes
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Axis
import org.bukkit.block.Block
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.command.ArgumentRef
import studio.sculk.command.CommandBuilder
import studio.sculk.paper.PaperProbes
import com.mojang.brigadier.arguments.ArgumentType as BrigadierType

/**
 * Paper argument types newer than the oldest Paper Sculk supports (1.21.4 has none of them). Declaring one of their
 * arguments on a server without it throws [UnsupportedOperationException], so a plugin that runs on older servers checks
 * [isAvailable] first and declares a fallback. Paper marks these factories experimental, and so does Sculk.
 */
@SculkExperimental
public enum class PaperArgumentFeature(internal val factory: String) {
    /** What [blockColumn] and [column] need. */
    COLUMNS("columnBlockPosition"),

    /** What [angle] needs. */
    ANGLE("angle"),

    /** What [axes] needs. */
    AXES("axes"),

    /** What [hexColor] needs. */
    HEX_COLOR("hexColor"),

    /** What [blockPredicate] needs. */
    BLOCK_PREDICATE("blockInWorldPredicate"),
    ;

    /** True when this server's Paper has the argument type, probed once. */
    public val isAvailable: Boolean get() = NewerArgumentTypes.adapter != null && this in NewerArgumentTypes.present
}

/** A block column: the block X and Z of a position whose height the command chooses, as `/forceload` reads one. */
@SculkStable
public class BlockColumn(public val x: Int, public val z: Int) {
    override fun equals(other: Any?): Boolean = other is BlockColumn && other.x == x && other.z == z

    override fun hashCode(): Int = 31 * x + z

    override fun toString(): String = "BlockColumn($x, $z)"
}

/** An exact column: the X and Z of a position whose height the command chooses, as `/spreadplayers` reads its centre. */
@SculkStable
public class Column(public val x: Double, public val z: Double) {
    override fun equals(other: Any?): Boolean = other is Column && other.x == x && other.z == z

    override fun hashCode(): Int = 31 * x.hashCode() + z.hashCode()

    override fun toString(): String = "Column($x, $z)"
}

/** A test for blocks in the world, such as `#minecraft:logs` or `chest[facing=north]`, as `/execute if block` reads it. */
@SculkStable
public fun interface BlockPredicate {
    /** True when [block] passes; a block in a chunk that is not loaded never passes, and its chunk is not loaded for it. */
    public fun test(block: Block): Boolean
}

/** Block X and Z, absolute or relative to the sender (`~ ~5`). Needs [PaperArgumentFeature.COLUMNS]. */
@SculkExperimental
public fun CommandBuilder.blockColumn(name: String): ArgumentRef<BlockColumn> =
    argument(name, NewerArgumentTypes.require(PaperArgumentFeature.COLUMNS).blockColumn().toPaper("block X and Z coordinates"))

/**
 * Exact X and Z, absolute or relative to the sender. With [centerIntegers], a whole number reads as the middle of its
 * block. Needs [PaperArgumentFeature.COLUMNS].
 */
@SculkExperimental
public fun CommandBuilder.column(name: String, centerIntegers: Boolean = false): ArgumentRef<Column> =
    argument(name, NewerArgumentTypes.require(PaperArgumentFeature.COLUMNS).column(centerIntegers).toPaper("X and Z coordinates"))

/** A yaw in degrees, absolute or relative to the sender (`~90`). Needs [PaperArgumentFeature.ANGLE]. */
@SculkExperimental
public fun CommandBuilder.angle(name: String): ArgumentRef<Float> =
    argument(name, NewerArgumentTypes.require(PaperArgumentFeature.ANGLE).angle().toPaper("an angle such as 90 or ~-45"))

/** A set of axes written as letters, such as `xz`, as `/execute align` reads it. Needs [PaperArgumentFeature.AXES]. */
@SculkExperimental
public fun CommandBuilder.axes(name: String): ArgumentRef<Set<Axis>> =
    argument(name, NewerArgumentTypes.require(PaperArgumentFeature.AXES).axes().toPaper("axes such as xz"))

/** A colour written as six hex digits, such as `ff8800`. Needs [PaperArgumentFeature.HEX_COLOR]. */
@SculkExperimental
public fun CommandBuilder.hexColor(name: String): ArgumentRef<TextColor> =
    argument(name, NewerArgumentTypes.require(PaperArgumentFeature.HEX_COLOR).hexColor().toPaper("a hex colour such as ff8800"))

/** A test for blocks in the world, as `/execute if block` reads it. Needs [PaperArgumentFeature.BLOCK_PREDICATE]. */
@SculkExperimental
public fun CommandBuilder.blockPredicate(name: String): ArgumentRef<BlockPredicate> =
    argument(name, NewerArgumentTypes.require(PaperArgumentFeature.BLOCK_PREDICATE).blockPredicate().toPaper("a block test"))

/** One newer native type and how its parsed value becomes what the executor reads. */
@SculkInternal
public class NewerArgumentType<T : Any>(public val native: BrigadierType<*>, public val resolve: (Any, CommandSourceStack) -> T)

/** The argument types newer than 1.21.4, compiled against the newest Paper in the adapters source set. */
@SculkInternal
public interface NewerArgumentAdapter {
    /** Block X and Z, absolute or relative to the sender. */
    public fun blockColumn(): NewerArgumentType<BlockColumn>

    /** Exact X and Z, absolute or relative to the sender; with [centerIntegers], a whole number reads as the middle of its block. */
    public fun column(centerIntegers: Boolean): NewerArgumentType<Column>

    /** A yaw in degrees, absolute or relative to the sender. */
    public fun angle(): NewerArgumentType<Float>

    /** A set of axes such as `xz`. */
    public fun axes(): NewerArgumentType<Set<Axis>>

    /** A colour written as six hex digits. */
    public fun hexColor(): NewerArgumentType<TextColor>

    /** A block test such as `#minecraft:logs`, as `/execute if block` reads it. */
    public fun blockPredicate(): NewerArgumentType<BlockPredicate>
}

private fun <T : Any> NewerArgumentType<T>.toPaper(expected: String): PaperArgument<T, Any> {
    // The resolver reads the native type's own result, so widening its type argument is safe.
    @Suppress("UNCHECKED_CAST")
    return paper(native as BrigadierType<Any>, expected, resolve = resolve)
}

/**
 * Loads the adapter only when every factory it links against is present, so a class compiled against the newest Paper is
 * never linked on a server that lacks one; Folia and Canvas fork Paper at their own commit, so the API is probed, never
 * the version.
 */
@OptIn(SculkExperimental::class)
internal object NewerArgumentTypes {
    val present: Set<PaperArgumentFeature> by lazy {
        PaperArgumentFeature.entries.filterTo(HashSet()) { PaperProbes.methodExists(ArgumentTypes::class.java, it.factory) }
    }

    val adapter: NewerArgumentAdapter? by lazy {
        PaperProbes.loadIf(
            present.size == PaperArgumentFeature.entries.size,
            NewerArgumentAdapter::class,
            "studio.sculk.command.paper.adapter.PaperNewerArgumentAdapter",
        )
    }

    fun require(feature: PaperArgumentFeature): NewerArgumentAdapter = adapter?.takeIf { feature.isAvailable }
        ?: throw UnsupportedOperationException(
            "This server's Paper has no ArgumentTypes.${feature.factory}(); check PaperArgumentFeature.$feature.isAvailable " +
                "before declaring the argument.",
        )
}
