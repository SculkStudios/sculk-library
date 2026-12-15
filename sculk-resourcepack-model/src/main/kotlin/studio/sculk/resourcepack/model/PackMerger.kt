package studio.sculk.resourcepack.model

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/** One pack to merge: its [owner] (a plugin name, for conflict reports) and its files by path. */
@SculkExperimental
public class PackContribution(public val owner: String, files: Map<String, ByteArray>) {
    /** The files, by path. */
    public val files: Map<String, ByteArray> = files.mapValues { it.value.copyOf() }

    init {
        files.keys.forEach { require(PackLimits.isSafePath(it)) { "$owner: '$it' is not a safe pack path." } }
    }

    override fun toString(): String = "PackContribution($owner, ${files.size} files)"
}

/** Two contributions that disagree about [path]; [kept] is the owner whose content the merged pack holds. */
@SculkExperimental
public class PackConflict(public val path: String, public val kept: String, public val dropped: String, public val detail: String) {
    override fun toString(): String = "$path: $kept and $dropped disagree ($detail); $kept's kept"
}

/** A merged pack: its files and every conflict found, each resolved for the earlier contribution. No `pack.mcmeta`. */
@SculkExperimental
public class MergedPack(files: Map<String, ByteArray>, conflicts: List<PackConflict>) {
    /** The files, by path, sorted. */
    public val files: Map<String, ByteArray> = files.toSortedMap()

    public val conflicts: List<PackConflict> = conflicts.toList()

    /** This pack, or a failure listing the conflicts when there are any: for a server that refuses to guess. */
    public fun requireNoConflicts(): SculkResult<MergedPack> = if (conflicts.isEmpty()) {
        SculkResult.success(this)
    } else {
        SculkFailure.InvalidInput("merged pack", "no conflicts", conflicts.joinToString("; ").take(MAX_SHOWN))
    }

    private companion object {
        const val MAX_SHOWN = 2000
    }
}

/**
 * Merges several plugins' packs into one, earlier contributions first in priority. Files that are equal merge
 * silently. Files Minecraft itself merges across packs are merged here the same way, so one pack serves every
 * plugin: a font's providers are concatenated (a character two plugins draw differently is a conflict), an
 * atlas's sources united, `sounds.json` events and language keys united (one defined differently twice is a
 * conflict). Any other file that differs is a conflict. Every conflict keeps the earlier contribution's
 * content. `pack.mcmeta` is left out: whoever serves the merged pack writes it.
 */
@SculkExperimental
public object PackMerger {
    /** [contributions] merged, the first highest. */
    public fun merge(contributions: List<PackContribution>): MergedPack {
        val owners = HashMap<String, MutableList<Pair<String, ByteArray>>>()
        contributions.forEach { contribution ->
            contribution.files.forEach { (path, bytes) ->
                if (path != "pack.mcmeta") owners.getOrPut(path) { ArrayList() }.add(contribution.owner to bytes)
            }
        }
        val conflicts = ArrayList<PackConflict>()
        val files = owners.mapValues { (path, versions) -> mergeFile(path, versions, conflicts) }
        return MergedPack(files, conflicts.sortedBy { it.path })
    }

    private fun mergeFile(path: String, versions: List<Pair<String, ByteArray>>, conflicts: MutableList<PackConflict>): ByteArray {
        val (firstOwner, firstBytes) = versions.first()
        if (versions.size == 1) return firstBytes
        val distinct = versions.distinctBy { Content(it.second) }
        if (distinct.size == 1) return firstBytes
        val kind = kindOf(path)
        if (kind == Kind.OPAQUE) {
            distinct.drop(1).forEach { conflicts += PackConflict(path, firstOwner, it.first, "different content") }
            return firstBytes
        }
        val parsed = ArrayList<Pair<String, JsonObject>>()
        distinct.forEach { (owner, bytes) ->
            val json = (JsonValue.parse(bytes, path) as? SculkResult.Success)?.value as? JsonObject
            if (json == null) conflicts += PackConflict(path, firstOwner, owner, "not a JSON object") else parsed += owner to json
        }
        if (parsed.isEmpty()) return firstBytes
        val merged = when (kind) {
            Kind.FONT -> mergeFonts(path, parsed, conflicts)
            Kind.ATLAS -> mergeLists(parsed, "sources")
            Kind.KEYED -> mergeKeys(path, parsed, conflicts)
            Kind.OPAQUE -> parsed.first().second
        }
        return merged.toBytes()
    }

    private class Content(private val bytes: ByteArray) {
        override fun hashCode(): Int = bytes.contentHashCode()

        override fun equals(other: Any?): Boolean = other is Content && bytes.contentEquals(other.bytes)
    }

    private enum class Kind { FONT, ATLAS, KEYED, OPAQUE }

    private fun kindOf(path: String): Kind {
        val parts = path.split('/')
        if (parts.size < 3 || parts[0] != "assets" || !path.endsWith(".json")) return Kind.OPAQUE
        return when {
            parts.size == 3 && parts[2] == "sounds.json" -> Kind.KEYED
            parts[2] == "lang" && parts.size == 4 -> Kind.KEYED
            parts[2] == "font" -> Kind.FONT
            parts[2] == "atlases" -> Kind.ATLAS
            else -> Kind.OPAQUE
        }
    }

    private fun mergeKeys(path: String, parsed: List<Pair<String, JsonObject>>, conflicts: MutableList<PackConflict>): JsonObject {
        val out = LinkedHashMap<String, JsonValue>()
        val from = HashMap<String, String>()
        parsed.forEach { (owner, json) ->
            json.entries.forEach { (key, value) ->
                val existing = out[key]
                when {
                    existing == null -> {
                        out[key] = value
                        from[key] = owner
                    }

                    existing != value -> conflicts += PackConflict(path, from.getValue(key), owner, "'$key' defined differently")
                }
            }
        }
        return JsonObject(out.toSortedMap())
    }

    private fun mergeLists(parsed: List<Pair<String, JsonObject>>, key: String): JsonObject {
        val items = LinkedHashSet<JsonValue>()
        parsed.forEach { (_, json) -> (json[key] as? JsonArray)?.items?.let(items::addAll) }
        return JsonObject.of(key to JsonArray(items.toList()))
    }

    private fun mergeFonts(path: String, parsed: List<Pair<String, JsonObject>>, conflicts: MutableList<PackConflict>): JsonObject {
        val providers = ArrayList<JsonValue>()
        val drawnBy = HashMap<Int, Pair<String, JsonValue>>()
        parsed.forEach { (owner, json) ->
            (json["providers"] as? JsonArray)?.items?.forEach { provider ->
                if (provider in providers) return@forEach
                characters(provider).forEach { codePoint ->
                    val earlier = drawnBy[codePoint]
                    if (earlier == null) {
                        drawnBy[codePoint] = owner to provider
                    } else if (earlier.first != owner) {
                        conflicts += PackConflict(path, earlier.first, owner, "U+%04X drawn by both".format(codePoint))
                    }
                }
                providers += provider
            }
        }
        return JsonObject.of("providers" to JsonArray(providers))
    }

    // The characters a bitmap or space provider defines; other providers define none Sculk can see.
    internal fun characters(provider: JsonValue): Set<Int> {
        val entry = provider as? JsonObject ?: return emptySet()
        return when ((entry["type"] as? JsonString)?.value?.removePrefix("minecraft:")) {
            "bitmap" -> (entry["chars"] as? JsonArray)?.items.orEmpty().filterIsInstance<JsonString>()
                .flatMap { row -> row.value.codePoints().toArray().toList() }.filter { it != 0 }.toSet()

            "space" -> (entry["advances"] as? JsonObject)?.entries?.keys.orEmpty().map { it.codePointAt(0) }.toSet()

            else -> emptySet()
        }
    }
}
