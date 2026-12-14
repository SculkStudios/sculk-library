package studio.sculk.region

import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey

/**
 * A named area with a priority and flags: a spawn, an arena, a shop, a claim. Where regions overlap,
 * the one with the higher [priority] decides a flag both set; see [RegionSet.flag]. Immutable.
 */
@SculkExperimental
public data class Region(
    /** Unique within an index: 1 to 64 lower-case letters, digits, `-` and `_`. */
    public val name: String,
    public val shape: RegionShape,
    public val priority: Int = 0,
    public val flags: RegionFlags = RegionFlags.EMPTY,
) {
    init {
        require(isValidName(name)) { "A region name is 1 to 64 lower-case letters, digits, - and _, but was '$name'." }
    }

    /** The world its shape is in. */
    public val world: WorldKey get() = shape.world

    /** The value of [flag] here, or null when this region does not set it. */
    public fun <T : Any> flag(flag: RegionFlag<T>): T? = flags[flag]

    /** This region with [flag] set to [value]. */
    public fun <T : Any> with(flag: RegionFlag<T>, value: T): Region = copy(flags = flags.with(flag, value))

    /** This region without [flag]. */
    public fun without(flag: RegionFlag<*>): Region = copy(flags = flags.without(flag))

    @SculkExperimental
    public companion object {
        private val NAME = Regex("[a-z0-9_-]{1,64}")

        /** Whether [name] can name a region. */
        public fun isValidName(name: String): Boolean = NAME.matches(name)
    }
}

/**
 * Regions that hold one place, or one player, highest [Region.priority] first and then by name.
 * Immutable.
 */
@SculkExperimental
public class RegionSet internal constructor(private val regions: List<Region>) : List<Region> by regions {
    /** The value of [flag] in the region with the highest priority that sets it, or null when none does. */
    public fun <T : Any> flag(flag: RegionFlag<T>): T? {
        for (region in regions) region.flags[flag]?.let { return it }
        return null
    }

    /** The region named [name] in this set, or null. */
    public fun find(name: String): Region? = regions.firstOrNull { it.name == name }

    /** Whether a region named [name] is in this set. */
    public operator fun contains(name: String): Boolean = regions.any { it.name == name }

    /** The names of the regions, in this set's order. */
    public val names: List<String> get() = regions.map { it.name }

    override fun equals(other: Any?): Boolean = other is RegionSet && other.regions == regions

    override fun hashCode(): Int = regions.hashCode()

    override fun toString(): String = names.toString()

    @SculkExperimental
    public companion object {
        /** No regions. */
        public val EMPTY: RegionSet = RegionSet(emptyList())

        internal val ORDER: Comparator<Region> = compareByDescending<Region> { it.priority }.thenBy { it.name }

        /** [regions] in a set's order. */
        public fun of(regions: Collection<Region>): RegionSet = if (regions.isEmpty()) EMPTY else RegionSet(regions.sortedWith(ORDER))
    }
}
