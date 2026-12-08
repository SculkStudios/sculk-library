package studio.sculk.resourcepack.model

import studio.sculk.annotation.SculkExperimental

/** A resource pack format, `46` or `97.1`; formats before 1.21.9 have minor 0. Ordered by major, then minor. */
@SculkExperimental
public class PackFormatNumber(public val major: Int, public val minor: Int = 0) : Comparable<PackFormatNumber> {
    init {
        require(major >= 1 && minor >= 0) { "A pack format is a positive major and a non-negative minor, not $major.$minor." }
    }

    /** Whether a client of this format reads `min_format` and `max_format` (snapshot 25w31a, before 1.21.9). */
    public val hasRanges: Boolean get() = major >= FIRST_RANGED

    override fun compareTo(other: PackFormatNumber): Int = compareValuesBy(this, other, PackFormatNumber::major, PackFormatNumber::minor)

    override fun equals(other: Any?): Boolean = other is PackFormatNumber && other.major == major && other.minor == minor

    override fun hashCode(): Int = major * 31 + minor

    /** `46`, or `97.1` when the minor is not 0. */
    override fun toString(): String = if (minor == 0) "$major" else "$major.$minor"

    @SculkExperimental
    public companion object {
        /** The first format whose `pack.mcmeta` declares `min_format` and `max_format`. */
        public const val FIRST_RANGED: Int = 65

        /** Parses `46` or `97.1`; anything else throws [IllegalArgumentException]. */
        public fun parse(text: String): PackFormatNumber {
            val parts = text.trim().split('.')
            val major = parts[0].toIntOrNull()
            val minor = if (parts.size == 2) parts[1].toIntOrNull() else 0
            require(parts.size <= 2 && major != null && minor != null) { "A pack format is a number such as 46 or 97.1, not '$text'." }
            return PackFormatNumber(major, minor)
        }
    }
}

/**
 * The resource pack format of each Minecraft version from 1.21.4 on, generated from `src/data/pack-formats.tsv`.
 * Anchored rows were read from `version.json` in the server jars `gradle/servers.json` pins, and a test fails when
 * a pinned anchor is missing; the rest come from minecraft.wiki. The 26.4 row (104.0) was read from the 26.4 build 50
 * jar, the pre-release anchor on Paper's alpha channel. On a running server read the format from the server itself instead.
 */
@SculkExperimental
public object PackFormatTable {
    /** One Minecraft version and its pack format. */
    @SculkExperimental
    public class Row(
        /** The Minecraft version, `1.21.4` or `26.3`. */
        public val version: String,
        public val format: PackFormatNumber,
        /** Whether the version is a Paper anchor Sculk pins and tests, with the format read from its jar. */
        public val anchored: Boolean,
        /** Where the number was read. */
        public val source: String,
    ) {
        override fun toString(): String = "$version=$format${if (anchored) "" else " (not anchored)"}"
    }

    /** Every row, oldest first. */
    public val ROWS: List<Row> = PackFormatRows.ROWS

    /** The anchored rows, oldest first. */
    public val ANCHORS: List<Row> get() = ROWS.filter { it.anchored }

    /** The newest anchored row's format: the newest format Sculk is tested on. */
    public val NEWEST_ANCHORED: PackFormatNumber get() = ANCHORS.last().format

    /** The row for exactly [version], or null; a pre-release such as `26.4-rc-2` has its release's row. */
    public fun row(version: String): Row? = version.substringBefore('-').let { release -> ROWS.firstOrNull { it.version == release } }

    /**
     * The format of [version]: its row's, or for a version between rows the row below it, which over-claims
     * rather than refusing a client that could load it. A version older than the first row takes the first row.
     */
    public fun formatOf(version: String): PackFormatNumber =
        ROWS.lastOrNull { compareVersions(it.version, version) <= 0 }?.format ?: ROWS.first().format

    /** The format the Minecraft [version] introduced, for rules: throws [IllegalArgumentException] when no row names it. */
    internal fun since(version: String): PackFormatNumber = requireNotNull(row(version)) { "No pack format row for $version." }.format

    /** Compares dotted versions numerically, `1.21.11` newer than `1.21.4` and `26.1` than both, ignoring a pre-release suffix. */
    public fun compareVersions(left: String, right: String): Int {
        val a = left.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val b = right.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(index) { 0 } - b.getOrElse(index) { 0 }
            if (difference != 0) return difference
        }
        return 0
    }
}
