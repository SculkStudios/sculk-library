package studio.sculk.tooling.pack

import studio.sculk.annotation.SculkInternal
import studio.sculk.resourcepack.model.PackRules
import studio.sculk.tooling.doctor.Severity

/**
 * The checks a pack source passes before it is zipped: resource-location paths, well-formed JSON, the
 * `pack.mcmeta` range against the plugin's versions, textures and models that models, item model definitions
 * and fonts name, sound files `sounds.json` names, PNG signatures and file sizes, then the pack model's version
 * rules (`PackRules`, PR001 to PR014) for the claimed formats. References into the
 * `minecraft` namespace are not checked: the vanilla assets are not in the pack, and the build does not ship them.
 */
@SculkInternal
public object PackValidator {
    private val NAMESPACE = Regex("[a-z0-9_.-]+")
    private val RESOURCE_PATH = Regex("[a-z0-9_./-]+")
    private val PNG = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a, 0x0a)
    private val ROOT_FILES = setOf("pack.mcmeta", "pack.png")

    /** Every problem with [files], a complete pack by relative path. */
    public fun validate(files: Map<String, ByteArray>, settings: PackSettings): List<PackProblem> {
        val problems = ArrayList<PackProblem>()
        fun error(path: String, message: String) = problems.add(PackProblem(Severity.ERROR, path, message))
        fun warn(path: String, message: String) = problems.add(PackProblem(Severity.WARNING, path, message))

        val parsed = HashMap<String, Any>()
        for ((path, bytes) in files) {
            if (bytes.size >
                settings.maxFileBytes
            ) {
                error(path, "${bytes.size} bytes, over the ${settings.maxFileBytes}-byte limit (resourcePack { maxFileSize })")
            }
            val assets = assetRoot(path)
            when {
                path in ROOT_FILES -> Unit

                assets == null -> warn(path, "outside assets/, so no client reads it")

                else -> {
                    val (namespace, rest) = assets
                    if (!NAMESPACE.matches(namespace)) error(path, "namespace '$namespace' is not a-z, 0-9, '_', '-', '.'")
                    if (!RESOURCE_PATH.matches(rest)) error(path, "a resource path is a-z, 0-9, '_', '-', '.', '/'; clients skip '$rest'")
                }
            }
            if (path.endsWith(".json") || path.endsWith(".mcmeta")) {
                try {
                    parsed[path] = JsonReader.parse(bytes.toString(Charsets.UTF_8))
                } catch (malformed: JsonSyntaxError) {
                    error(path, "not well-formed JSON: ${malformed.message}")
                }
            }
            if (path.endsWith(".png") &&
                (bytes.size < PNG.size || !bytes.copyOf(PNG.size).contentEquals(PNG))
            ) {
                error(path, "not a PNG image")
            }
        }

        val mcmeta = parsed["pack.mcmeta"]
        when {
            mcmeta == null -> if ("pack.mcmeta" in files) Unit else error("pack.mcmeta", "missing")

            PackFormats.declaredRange(mcmeta) == null -> error("pack.mcmeta", "declares no pack format")

            else -> {
                val declared = PackFormats.declaredRange(mcmeta)
                if (declared != null && (settings.minFormat < declared.start || settings.maxFormat > declared.endInclusive)) {
                    warn(
                        "pack.mcmeta",
                        "declares formats ${declared.start} to ${declared.endInclusive}, but the plugin claims ${settings.minFormat} " +
                            "to ${settings.maxFormat}; clients outside the declared range warn that the pack is incompatible",
                    )
                }
            }
        }

        fun exists(id: String, kind: String, extension: String, path: String, what: String) {
            val location = Location.parse(id)
            if (location == null) {
                error(path, "'$id' is not a resource location")
                return
            }
            if (location.namespace == "minecraft") return
            val target = "assets/${location.namespace}/$kind/${location.path}$extension"
            val overlayHit = files.keys.any { it.endsWith("/$target") }
            if (target !in files && !overlayHit) error(path, "$what '$id' has no $target in the pack")
        }

        for ((path, json) in parsed) {
            val (namespace, rest) = assetRoot(path) ?: continue
            when {
                rest.startsWith("models/") -> model(json, path, ::exists)
                rest.startsWith("items/") -> itemDefinition(json, path, ::exists)
                rest.startsWith("font/") && rest.endsWith(".json") -> font(json, path, ::exists)
                rest == "sounds.json" -> sounds(json, namespace, path, ::exists, ::error)
            }
        }
        PackRules.check(files, settings.minFormat, settings.maxFormat).forEach { finding ->
            problems += PackProblem(finding.severity, finding.path, "${finding.rule}: ${finding.message}")
        }
        return problems
    }

    /** `assets/<namespace>/<rest>`, also inside an overlay directory; null for anything else. */
    internal fun assetRoot(path: String): Pair<String, String>? {
        val index = if (path.startsWith("assets/")) 0 else path.indexOf("/assets/").takeIf { it > 0 }?.plus(1) ?: return null
        val parts = path.substring(index).split('/', limit = 3)
        return if (parts.size == 3) parts[1] to parts[2] else null
    }

    private fun model(json: Any, path: String, exists: (String, String, String, String, String) -> Unit) {
        val model = json as? Map<*, *> ?: return
        (model["parent"] as? String)?.takeUnless { it.startsWith("builtin/") }?.let { exists(it, "models", ".json", path, "parent") }
        (model["textures"] as? Map<*, *>)?.values?.forEach { value ->
            val sprite = when (value) {
                is String -> value
                is Map<*, *> -> value["sprite"] as? String
                else -> null
            }
            sprite?.takeUnless { it.startsWith("#") }?.let { exists(it, "textures", ".png", path, "texture") }
        }
    }

    // An item model definition nests models in conditions, selects and ranges; every "model" type names one.
    private fun itemDefinition(json: Any, path: String, exists: (String, String, String, String, String) -> Unit) {
        when (json) {
            is Map<*, *> -> {
                val type = (json["type"] as? String)?.removePrefix("minecraft:")
                val model = json["model"]
                if (type == "model" && model is String) exists(model, "models", ".json", path, "model")
                json.values.forEach { it?.let { child -> itemDefinition(child, path, exists) } }
            }

            is List<*> -> json.forEach { it?.let { child -> itemDefinition(child, path, exists) } }
        }
    }

    private fun font(json: Any, path: String, exists: (String, String, String, String, String) -> Unit) {
        ((json as? Map<*, *>)?.get("providers") as? List<*>)?.forEach { provider ->
            val entry = provider as? Map<*, *> ?: return@forEach
            if ((entry["type"] as? String)?.removePrefix("minecraft:") == "bitmap") {
                // A bitmap file is a texture path with its extension, relative to textures/.
                (entry["file"] as? String)?.let { exists(it, "textures", "", path, "bitmap") }
            }
        }
    }

    private fun sounds(
        json: Any,
        namespace: String,
        path: String,
        exists: (String, String, String, String, String) -> Unit,
        error: (String, String) -> Boolean,
    ) {
        val events = json as? Map<*, *>
        if (events == null) {
            error(path, "a sounds.json is an object of sound events")
            return
        }
        events.forEach { (event, definition) ->
            ((definition as? Map<*, *>)?.get("sounds") as? List<*>)?.forEach { sound ->
                val (name, type) = when (sound) {
                    is String -> sound to "file"
                    is Map<*, *> -> (sound["name"] as? String) to (sound["type"] as? String ?: "file")
                    else -> null to "file"
                }
                if (name != null && type == "file") {
                    val id = if (':' in name) name else "$namespace:$name"
                    exists(id, "sounds", ".ogg", path, "sound of '$event'")
                }
            }
        }
    }

    /** A `namespace:path` resource location; the namespace defaults to `minecraft`. */
    internal data class Location(val namespace: String, val path: String) {
        companion object {
            fun parse(id: String): Location? {
                val namespace = if (':' in id) id.substringBefore(':') else "minecraft"
                val path = id.substringAfter(':')
                return if (NAMESPACE.matches(namespace) && RESOURCE_PATH.matches(path)) Location(namespace, path) else null
            }
        }
    }
}
