package studio.sculk.resourcepack.model

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.Severity

/** One problem [PackRules] found: the [rule] id (`PR001`), how bad it is, the file and what to do. */
@SculkExperimental
public class PackFinding(public val rule: String, public val severity: Severity, public val path: String, public val message: String) {
    override fun equals(other: Any?): Boolean =
        other is PackFinding && other.rule == rule && other.severity == severity && other.path == path && other.message == message

    override fun hashCode(): Int = listOf(rule, severity, path, message).hashCode()

    override fun toString(): String = "$severity $rule $path: $message"
}

// Dokka 2.3 writes an identity hash into a code span inside a table, so the javadoc jar would differ on every
// build: the table quotes names instead.

/**
 * The version rules a pack is checked against for the clients it claims, from 1.21.4 to 26.4: types, fields and
 * paths Minecraft added, renamed or removed, keyed on [PackFormatTable] so each rule names the version it is about.
 * A file inside an overlay is judged by the overlay's formats, so a pack can keep a removed feature for old
 * clients in an overlay that ends before the removal. References, JSON syntax and sizes are not checked here.
 *
 * | Rule | Severity | What |
 * | --- | --- | --- |
 * | PR001 | error | special models 'bed', 'standing_sign', 'hanging_sign' for a client of 26.2 or later (removed) |
 * | PR002 | error | the 'map_color' tint for a client of 26.3 or later (removed) |
 * | PR003 | error | the 'component' condition or select property for a 1.21.4 client (added in 1.21.5; 1.21.4 rejects the definition) |
 * | PR004 | warning | 'oversized_in_gui' before 1.21.6, 'swap_animation_scale' before 1.21.11, 'transformation' before 26.1 (ignored) |
 * | PR005 | warning | the 'on_shelf' display context before 1.21.9 |
 * | PR006 | warning | 'minecraft:intentionally_empty' in 'sounds.json' for 26.4 (removed) |
 * | PR007 | warning | language keys under 'menu.custom_options' or 'menu.custom_screen_info' for 26.4 (ignored) |
 * | PR008 | warning | core shaders or post effects outside an overlay (they break with each release) |
 * | PR009 | warning | 'darkened_cutout_mipmap' in a texture '.mcmeta' for 1.21.11 or later (replaced by 'mipmap_strategy') |
 * | PR010 | warning | trim palettes under 'textures/trims/color_palettes/' for 26.3 or later (moved to 'textures/palettes/') |
 * | PR011 | error | a bitmap font provider whose rows differ in length, or whose image does not divide into its grid |
 * | PR012 | warning | a character two providers of one font define (the first wins) |
 * | PR013 | warning | a PNG over 8192 pixels a side |
 * | PR014 | warning | an overlay whose formats reach outside the pack's |
 */
@SculkExperimental
public object PackRules {
    private val V1_21_5 = PackFormatTable.since("1.21.5")
    private val V1_21_6 = PackFormatTable.since("1.21.6")
    private val V1_21_9 = PackFormatTable.since("1.21.9")
    private val V1_21_11 = PackFormatTable.since("1.21.11")
    private val V26_1 = PackFormatTable.since("26.1")
    private val V26_2 = PackFormatTable.since("26.2")
    private val V26_3 = PackFormatTable.since("26.3")
    private val V26_4 = PackFormatTable.since("26.4")

    /** Every finding for [files], a pack by path, claimed for formats [min] to [max]. */
    public fun check(files: Map<String, ByteArray>, min: PackFormatNumber, max: PackFormatNumber): List<PackFinding> {
        require(min <= max) { "A format range runs from low to high, not $min to $max." }
        val findings = ArrayList<PackFinding>()
        val overlays = overlays(files["pack.mcmeta"])
        overlays.forEach { (directory, range) ->
            if (range.start < min || range.endInclusive > max) {
                findings += PackFinding(
                    "PR014",
                    Severity.WARNING,
                    "pack.mcmeta",
                    "overlay '$directory' claims ${range.start} to ${range.endInclusive}, outside the pack's $min to $max",
                )
            }
        }
        for ((path, bytes) in files.toSortedMap()) {
            val overlay = overlays.entries.firstOrNull { path.startsWith(it.key + "/") }
            val low = overlay?.value?.start?.let { maxOf(it, min) } ?: min
            val high = overlay?.value?.endInclusive?.let { minOf(it, max) } ?: max
            if (low > high) continue
            val scope = Scope(path, if (overlay == null) path else path.removePrefix(overlay.key + "/"), low, high, findings)
            scope.check(bytes, files, overlay != null)
        }
        return findings
    }

    private class Scope(
        val path: String,
        val inner: String,
        val low: PackFormatNumber,
        val high: PackFormatNumber,
        val findings: MutableList<PackFinding>,
    ) {
        fun report(rule: String, severity: Severity, message: String) {
            findings += PackFinding(rule, severity, path, message)
        }

        val parts = inner.split('/')
        val namespace = if (parts.size >= 3 && parts[0] == "assets") parts[1] else null
        val kind = if (namespace != null) parts[2] else null

        fun check(bytes: ByteArray, files: Map<String, ByteArray>, inOverlay: Boolean) {
            if (namespace == null) return
            if (!inOverlay && (kind == "shaders" || kind == "post_effect")) {
                report(
                    "PR008",
                    Severity.WARNING,
                    "shaders change with every release; put them in an overlay bounded to the formats they were written for",
                )
            }
            if (inner.contains("/textures/trims/color_palettes/") && high >= V26_3) {
                report("PR010", Severity.WARNING, "26.3 reads palettes from textures/palettes/; this path reaches clients up to $high")
            }
            if (inner.endsWith(".png")) {
                val size = Png.size(bytes)
                if (size != null && (size.first > Png.MAX_SIDE || size.second > Png.MAX_SIDE)) {
                    report("PR013", Severity.WARNING, "${size.first}x${size.second} is over ${Png.MAX_SIDE} pixels a side")
                }
            }
            val json = if (inner.endsWith(".json") || inner.endsWith(".mcmeta")) {
                (JsonValue.parse(bytes, path) as? SculkResult.Success)?.value ?: return
            } else {
                return
            }
            when {
                kind == "items" -> itemDefinition(json)
                kind == "sounds.json" -> sounds(json)
                kind == "lang" -> language(json)
                kind == "font" -> font(json, files)
                kind == "textures" && inner.endsWith(".png.mcmeta") -> textureMeta(json)
            }
        }

        private fun itemDefinition(json: JsonValue) {
            val root = json as? JsonObject ?: return
            if (root["oversized_in_gui"] != null && low < V1_21_6) newerField("oversized_in_gui", "1.21.6")
            if (root["swap_animation_scale"] != null && low < V1_21_11) newerField("swap_animation_scale", "1.21.11")
            root["model"]?.let(::node)
        }

        private fun newerField(field: String, version: String) {
            report("PR004", Severity.WARNING, "'$field' needs $version; clients from $low ignore it")
        }

        private fun node(value: JsonValue) {
            val node = value as? JsonObject ?: return
            val type = node.type()
            val property = (node["property"] as? JsonString)?.value?.removePrefix("minecraft:")
            when (type) {
                "model" -> {
                    if (node["transformation"] != null && low < V26_1) newerField("transformation", "26.1")
                    (node["tints"] as? JsonArray)?.items?.forEach { tint ->
                        if ((tint as? JsonObject)?.type() == "map_color" && high >= V26_3) {
                            report(
                                "PR002",
                                Severity.ERROR,
                                "the map_color tint was removed in 26.3; clients up to $high draw the missing model",
                            )
                        }
                    }
                }

                "special" -> {
                    val special = (node["model"] as? JsonObject)?.type()
                    if (special in REMOVED_IN_26_2 && high >= V26_2) {
                        report(
                            "PR001",
                            Severity.ERROR,
                            "the special model '$special' was removed in 26.2; clients up to $high draw the missing model",
                        )
                    }
                }

                "condition", "select" -> if (property == "component" && low < V1_21_5) {
                    report(
                        "PR003",
                        Severity.ERROR,
                        "the 'component' $type property needs 1.21.5; a $low client rejects the whole definition",
                    )
                }
            }
            if (type == "select" && property == "display_context" && low < V1_21_9) {
                val values = (node["cases"] as? JsonArray)?.items.orEmpty().flatMap { case ->
                    when (val match = (case as? JsonObject)?.get("when")) {
                        is JsonArray -> match.items
                        null -> emptyList()
                        else -> listOf(match)
                    }
                }
                if (JsonString("on_shelf") in values) {
                    report(
                        "PR005",
                        Severity.WARNING,
                        "the on_shelf display context needs 1.21.9; clients from $low may reject the definition",
                    )
                }
            }
            listOf("on_true", "on_false", "fallback").forEach { key -> node[key]?.let(::node) }
            (node["models"] as? JsonArray)?.items?.forEach(::node)
            (node["cases"] as? JsonArray)?.items?.forEach { (it as? JsonObject)?.get("model")?.let(::node) }
            (node["entries"] as? JsonArray)?.items?.forEach { (it as? JsonObject)?.get("model")?.let(::node) }
        }

        private fun sounds(json: JsonValue) {
            if (high < V26_4) return
            (json as? JsonObject)?.entries?.forEach { (event, definition) ->
                val sounds = ((definition as? JsonObject)?.get("sounds") as? JsonArray)?.items.orEmpty()
                val names = sounds.mapNotNull { sound ->
                    when (sound) {
                        is JsonString -> sound.value
                        is JsonObject -> (sound["name"] as? JsonString)?.value
                        else -> null
                    }
                }
                if (names.any { it == "intentionally_empty" || it == "minecraft:intentionally_empty" }) {
                    report(
                        "PR006",
                        Severity.WARNING,
                        "'$event' uses minecraft:intentionally_empty, removed in 26.4; leave its sounds empty instead",
                    )
                }
            }
        }

        private fun language(json: JsonValue) {
            if (high < V26_4) return
            (json as? JsonObject)?.entries?.keys?.filter {
                it.startsWith("menu.custom_options") || it.startsWith("menu.custom_screen_info")
            }
                ?.forEach { report("PR007", Severity.WARNING, "26.4 ignores packs' '$it'") }
        }

        private fun textureMeta(json: JsonValue) {
            val texture = (json as? JsonObject)?.get("texture") as? JsonObject ?: return
            if (texture["darkened_cutout_mipmap"] != null && high >= V1_21_11) {
                report("PR009", Severity.WARNING, "darkened_cutout_mipmap was replaced by mipmap_strategy in 1.21.11")
            }
        }

        private fun font(json: JsonValue, files: Map<String, ByteArray>) {
            val providers = ((json as? JsonObject)?.get("providers") as? JsonArray)?.items.orEmpty()
            val seen = HashSet<Int>()
            providers.forEachIndexed { index, provider ->
                val entry = provider as? JsonObject ?: return@forEachIndexed
                if (entry.type() == "bitmap") bitmap(index, entry, files)
                val repeated = PackMerger.characters(provider).filterNot(seen::add)
                if (repeated.isNotEmpty()) {
                    val shown = repeated.take(MAX_SHOWN).joinToString { "U+%04X".format(it) }
                    report("PR012", Severity.WARNING, "provider $index defines $shown again; the first provider wins")
                }
            }
        }

        private fun bitmap(index: Int, entry: JsonObject, files: Map<String, ByteArray>) {
            val rows = (entry["chars"] as? JsonArray)?.items.orEmpty().map { (it as? JsonString)?.value.orEmpty() }
            val columns = rows.firstOrNull()?.let { it.codePointCount(0, it.length) } ?: 0
            if (columns == 0 || rows.any { it.codePointCount(0, it.length) != columns }) {
                report("PR011", Severity.ERROR, "provider $index: chars rows are of equal, non-zero length")
                return
            }
            val file = (entry["file"] as? JsonString)?.value ?: return
            val id = (ResourceId.parse(file) as? SculkResult.Success)?.value ?: return
            val texture = id.file("textures", "")
            val size = Png.size((files[texture] ?: files.entries.firstOrNull { it.key.endsWith("/$texture") }?.value) ?: return) ?: return
            if (size.first % columns != 0 || size.second % rows.size != 0) {
                report(
                    "PR011",
                    Severity.ERROR,
                    "provider $index: $texture is ${size.first}x${size.second}, not divisible into ${rows.size}x$columns cells",
                )
            }
        }

        private fun JsonObject.type(): String? = (this["type"] as? JsonString)?.value?.removePrefix("minecraft:")
    }

    private val REMOVED_IN_26_2 = setOf("bed", "standing_sign", "hanging_sign")
    private const val MAX_SHOWN = 8

    /** Overlay directory to formats, from a `pack.mcmeta`; empty when it has none or cannot be read. */
    internal fun overlays(mcmeta: ByteArray?): Map<String, ClosedRange<PackFormatNumber>> {
        val root = mcmeta?.let { (JsonValue.parse(it, "pack.mcmeta") as? SculkResult.Success)?.value as? JsonObject } ?: return emptyMap()
        val entries = ((root["overlays"] as? JsonObject)?.get("entries") as? JsonArray)?.items.orEmpty()
        val result = LinkedHashMap<String, ClosedRange<PackFormatNumber>>()
        entries.forEach { value ->
            val entry = value as? JsonObject ?: return@forEach
            val directory = (entry["directory"] as? JsonString)?.value ?: return@forEach
            val min = format(entry["min_format"])
            val max = format(entry["max_format"])
            val range = if (min != null && max != null) min..max else legacy(entry["formats"])
            if (range != null) result[directory] = range
        }
        return result
    }

    private fun format(value: JsonValue?): PackFormatNumber? = when (value) {
        is JsonNumber -> (value.value as? Long)?.toInt()?.takeIf { it > 0 }?.let { PackFormatNumber(it) }

        is JsonArray -> ((value.items.getOrNull(0) as? JsonNumber)?.value as? Long)?.toInt()?.takeIf { it > 0 }?.let { major ->
            PackFormatNumber(major, (((value.items.getOrNull(1) as? JsonNumber)?.value as? Long) ?: 0L).toInt().coerceAtLeast(0))
        }

        else -> null
    }

    private fun legacy(value: JsonValue?): ClosedRange<PackFormatNumber>? = when (value) {
        is JsonNumber -> format(value)?.let { it..it }
        is JsonArray -> format(value.items.getOrNull(0))?.let { low -> format(value.items.getOrNull(1))?.let { low..it } }
        is JsonObject -> format(value["min_inclusive"])?.let { low -> format(value["max_inclusive"])?.let { low..it } }
        else -> null
    }
}
