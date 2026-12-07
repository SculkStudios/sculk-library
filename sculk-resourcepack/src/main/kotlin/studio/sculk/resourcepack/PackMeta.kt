package studio.sculk.resourcepack

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * A resource pack format. Minecraft 1.21.9 added a [minor] part, so 69.0 and 97.1 are formats; older
 * versions have only a [major] and their minor is 0. Ordered by major, then minor.
 */
@SculkExperimental
public class PackFormat(public val major: Int, public val minor: Int = 0) : Comparable<PackFormat> {
    init {
        require(major >= 1 && minor >= 0) { "A pack format is a positive major and a non-negative minor, not $major.$minor." }
    }

    /** Whether a client of this format reads `min_format` and `max_format`. */
    public val hasRanges: Boolean get() = major >= FIRST_RANGED

    override fun compareTo(other: PackFormat): Int = compareValuesBy(this, other, PackFormat::major, PackFormat::minor)

    override fun equals(other: Any?): Boolean = other is PackFormat && other.major == major && other.minor == minor

    override fun hashCode(): Int = major * 31 + minor

    override fun toString(): String = "$major.$minor"

    @SculkExperimental
    public companion object {
        /** The first resource pack format whose `pack.mcmeta` declares `min_format` and `max_format` (snapshot 25w31a, before 1.21.9). */
        public const val FIRST_RANGED: Int = 65

        /**
         * The format of the server this runs on, read from the `version.json` Mojang ships in every
         * server jar, so a new Minecraft version needs no table update. Fails with
         * [SculkFailure.InvalidInput] when the jar has no such file or it has no pack version.
         */
        public fun ofServer(loader: ClassLoader = PackFormat::class.java.classLoader): SculkResult<PackFormat> {
            val stream = loader.getResourceAsStream("version.json")
                ?: ClassLoader.getSystemClassLoader().getResourceAsStream("version.json")
                ?: return SculkFailure.InvalidInput("version.json", "the server jar's version metadata", "no such resource")
            return fromVersionJson(stream.use { String(it.readBytes(), Charsets.UTF_8) })
        }

        /**
         * The resource pack format in a server's `version.json`: `pack_version.resource` up to 1.21.8,
         * `pack_version.resource_major` and `resource_minor` from 1.21.9.
         */
        public fun fromVersionJson(json: String): SculkResult<PackFormat> {
            val packVersion = try {
                JsonParser.parseString(json).asJsonObjectOrNull()?.get("pack_version")
            } catch (malformed: JsonParseException) {
                return SculkFailure.InvalidInput("version.json", "JSON", malformed.message ?: "malformed JSON")
            }
            val missing = SculkFailure.InvalidInput(
                "version.json",
                "a pack_version with a resource format",
                packVersion?.toString() ?: "none",
            )
            val version =
                packVersion?.asJsonObjectOrNull()
                    ?: return SculkResult.success(packVersion?.intOrNull()?.let(::PackFormat) ?: return missing)
            val major = version.get("resource_major")?.intOrNull() ?: version.get("resource")?.intOrNull() ?: return missing
            val minor = version.get("resource_minor")?.intOrNull() ?: 0
            return SculkResult.success(PackFormat(major, minor))
        }
    }
}

/** The formats from [min] to [max], both included. */
@SculkExperimental
public class PackFormatRange(public val min: PackFormat, public val max: PackFormat = min) {
    init {
        require(min <= max) { "A format range runs from low to high, not $min to $max." }
    }

    /** Whether [format] is in this range. */
    public fun includes(format: PackFormat): Boolean = format >= min && format <= max

    override fun equals(other: Any?): Boolean = other is PackFormatRange && other.min == min && other.max == max

    override fun hashCode(): Int = min.hashCode() * 31 + max.hashCode()

    override fun toString(): String = "$min..$max"
}

/** A directory of the pack that applies only to clients whose format is in [formats]. */
@SculkExperimental
public class PackOverlay(public val directory: String, public val formats: PackFormatRange) {
    init {
        require(DIRECTORY.matches(directory)) { "An overlay directory is 1 to 64 of a-z, 0-9, '_', '-', '/', '.', not '$directory'." }
    }

    override fun toString(): String = "PackOverlay($directory, $formats)"

    private companion object {
        private val DIRECTORY = Regex("[a-z0-9_./-]{1,64}")
    }
}

/**
 * A `pack.mcmeta`: a plain-text [description], the [formats] the pack supports, and [overlays].
 *
 * [toJson] writes what every client in the range reads: `min_format` and `max_format` when the range
 * reaches a client of format [PackFormat.FIRST_RANGED] or later, and `pack_format` with
 * `supported_formats` when it reaches an older client, so one pack serves 1.21.4 and 26.3 alike.
 * Overlays get the same pair of fields. Take [formats] from [PackFormat.ofServer] rather than a table.
 */
@SculkExperimental
public class PackMeta(
    public val description: String,
    public val formats: PackFormatRange,
    public val overlays: List<PackOverlay> = emptyList(),
) {
    /** The file's text, UTF-8 JSON in a fixed key order, so the same meta always hashes the same. */
    public fun toJson(): String {
        val pack = JsonObject()
        pack.addProperty("description", description)
        writeRange(pack, formats, legacyKey = "supported_formats", withPackFormat = true)
        val root = JsonObject()
        root.add("pack", pack)
        if (overlays.isNotEmpty()) {
            val entries = com.google.gson.JsonArray()
            overlays.forEach { overlay ->
                val entry = JsonObject()
                entry.addProperty("directory", overlay.directory)
                writeRange(entry, overlay.formats, legacyKey = "formats", withPackFormat = false)
                entries.add(entry)
            }
            val wrapper = JsonObject()
            wrapper.add("entries", entries)
            root.add("overlays", wrapper)
        }
        return com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n"
    }

    private fun writeRange(target: JsonObject, range: PackFormatRange, legacyKey: String, withPackFormat: Boolean) {
        if (!range.min.hasRanges) {
            // Clients before 1.21.9 read only whole formats and ignore the newer fields.
            if (withPackFormat) target.addProperty("pack_format", range.min.major)
            val legacy = JsonObject()
            legacy.addProperty("min_inclusive", range.min.major)
            legacy.addProperty("max_inclusive", range.max.major)
            target.add(legacyKey, legacy)
        }
        if (range.max.hasRanges) {
            target.add("min_format", pair(range.min))
            target.add("max_format", pair(range.max))
        }
    }

    private fun pair(format: PackFormat): com.google.gson.JsonArray = com.google.gson.JsonArray().apply {
        add(format.major)
        add(format.minor)
    }

    override fun toString(): String = "PackMeta($formats, ${overlays.size} overlays)"
}

private fun com.google.gson.JsonElement.asJsonObjectOrNull(): JsonObject? = if (isJsonObject) asJsonObject else null

private fun com.google.gson.JsonElement.intOrNull(): Int? =
    if (isJsonPrimitive && asJsonPrimitive.isNumber) asJsonPrimitive.asNumber.toInt().takeIf { it > 0 } else null
