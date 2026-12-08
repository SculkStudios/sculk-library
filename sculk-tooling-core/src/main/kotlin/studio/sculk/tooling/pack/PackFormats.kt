package studio.sculk.tooling.pack

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.JsonText
import studio.sculk.tooling.MinecraftVersions

/** A resource pack format, `46` or `97.1`; formats before 1.21.9 have minor 0. Ordered by major, then minor. */
@SculkInternal
public data class PackFormatNumber(val major: Int, val minor: Int = 0) : Comparable<PackFormatNumber> {
    init {
        require(major >= 1 && minor >= 0) { "A pack format is a positive major and a non-negative minor, not $major.$minor." }
    }

    /** Whether a client of this format reads `min_format` and `max_format` (snapshot 25w31a, before 1.21.9). */
    public val hasRanges: Boolean get() = major >= FIRST_RANGED

    override fun compareTo(other: PackFormatNumber): Int = compareValuesBy(this, other, PackFormatNumber::major, PackFormatNumber::minor)

    override fun toString(): String = if (minor == 0) "$major" else "$major.$minor"

    @SculkInternal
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
 * The resource pack format of each Paper anchor Sculk pins, read from `version.json` in the pinned server
 * jars (`gradle/servers.json`) on 2026-12-08. The runtime reads its server's format instead
 * (`PackFormat.ofServer`); the build has no server, so it uses this table, which a test keeps in step with
 * the pinned anchors.
 */
@SculkInternal
public object PackFormats {
    /** Anchor to format, oldest first. */
    public val ANCHORS: Map<String, PackFormatNumber> = linkedMapOf(
        "1.21.4" to PackFormatNumber(46),
        "1.21.11" to PackFormatNumber(75, 0),
        "26.1.2" to PackFormatNumber(84, 0),
        "26.2" to PackFormatNumber(88, 0),
        "26.3" to PackFormatNumber(97, 1),
    )

    /** The newest anchor's format. */
    public val NEWEST: PackFormatNumber get() = ANCHORS.values.last()

    /**
     * The format to claim as the oldest a plugin for [minecraftVersion] supports: its anchor's, or for a version
     * between anchors the anchor below it, which over-claims rather than refusing a client that could load it.
     */
    public fun forVersion(minecraftVersion: String): PackFormatNumber =
        ANCHORS.entries.lastOrNull { MinecraftVersions.compare(it.key, minecraftVersion) <= 0 }?.value ?: ANCHORS.values.first()

    /**
     * A `pack.mcmeta` for [description] and the formats [min] to [max], in a fixed key order: `pack_format` and
     * `supported_formats` when the range reaches a client older than [PackFormatNumber.FIRST_RANGED],
     * `min_format` and `max_format` when it reaches a newer one, as `sculk-resourcepack`'s `PackMeta` writes.
     */
    public fun mcmeta(description: String, min: PackFormatNumber, max: PackFormatNumber): String {
        require(min <= max) { "A format range runs from low to high, not $min to $max." }
        val fields = buildList {
            add("\"description\": ${JsonText.string(description)}")
            if (!min.hasRanges) {
                add("\"pack_format\": ${min.major}")
                add("\"supported_formats\": {\"min_inclusive\": ${min.major}, \"max_inclusive\": ${max.major}}")
            }
            if (max.hasRanges) {
                add("\"min_format\": [${min.major}, ${min.minor}]")
                add("\"max_format\": [${max.major}, ${max.minor}]")
            }
        }
        return "{\n  \"pack\": {\n    " + fields.joinToString(",\n    ") + "\n  }\n}\n"
    }

    /**
     * The range a parsed `pack.mcmeta` declares, or null when it declares none: `min_format`/`max_format` win
     * over `supported_formats`, which wins over a bare `pack_format`.
     */
    internal fun declaredRange(mcmeta: Any): ClosedRange<PackFormatNumber>? {
        val pack = (mcmeta as? Map<*, *>)?.get("pack") as? Map<*, *> ?: return null
        fun format(value: Any?): PackFormatNumber? = when (value) {
            is Long -> value.toInt().takeIf { it > 0 }?.let { PackFormatNumber(it) }

            is List<*> -> (value.getOrNull(0) as? Long)?.toInt()?.takeIf { it > 0 }?.let {
                PackFormatNumber(
                    it,
                    (
                        (value.getOrNull(1) as? Long)
                            ?: 0L
                        ).toInt(),
                )
            }

            else -> null
        }
        val min = format(pack["min_format"])
        val max = format(pack["max_format"])
        if (min != null && max != null) return min..max
        val legacy = when (val supported = pack["supported_formats"]) {
            is Map<*, *> -> format(supported["min_inclusive"])?.let { low -> format(supported["max_inclusive"])?.let { low..it } }
            is List<*> -> format(supported.getOrNull(0))?.let { low -> format(supported.getOrNull(1))?.let { low..it } }
            is Long -> format(supported)?.let { it..it }
            else -> null
        }
        val single = format(pack["pack_format"])
        return legacy ?: single?.let { it..it }
    }
}
