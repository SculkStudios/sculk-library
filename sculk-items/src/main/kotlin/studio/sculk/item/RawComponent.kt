package studio.sculk.item

import io.papermc.paper.datacomponent.DataComponentType
import studio.sculk.annotation.SculkExperimental

/**
 * A data component written exactly as given, for components Sculk does not model; see
 * [ItemSpecBuilder.component]. Sculk does not check raw values against Minecraft's limits.
 */
@SculkExperimental
public sealed class RawComponent {
    public abstract val type: DataComponentType

    /** Sets [type] to [value]. */
    @SculkExperimental
    public class Valued<T : Any>(override val type: DataComponentType.Valued<T>, public val value: T) : RawComponent() {
        override fun equals(other: Any?): Boolean = other is Valued<*> && other.type == type && other.value == value

        override fun hashCode(): Int = 31 * type.hashCode() + value.hashCode()

        override fun toString(): String = "RawComponent.Valued(${type.key().asString()}=$value)"
    }

    /** Sets the flag component [type], such as `minecraft:glider`. */
    @SculkExperimental
    public class Flag(override val type: DataComponentType.NonValued) : RawComponent() {
        override fun equals(other: Any?): Boolean = other is Flag && other.type == type

        override fun hashCode(): Int = type.hashCode()

        override fun toString(): String = "RawComponent.Flag(${type.key().asString()})"
    }

    /** Removes [type], including a default the material has. */
    @SculkExperimental
    public class Removed(override val type: DataComponentType) : RawComponent() {
        override fun equals(other: Any?): Boolean = other is Removed && other.type == type

        override fun hashCode(): Int = -type.hashCode()

        override fun toString(): String = "RawComponent.Removed(${type.key().asString()})"
    }
}
