package studio.sculk.resourcepack.model

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/** What a pack may hold: [maxFileBytes] per file, [maxTotalBytes] in all and [maxFiles] files. */
@SculkExperimental
public class PackLimits(
    public val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    public val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    public val maxFiles: Int = DEFAULT_MAX_FILES,
) {
    init {
        require(maxFileBytes > 0 && maxTotalBytes >= maxFileBytes && maxFiles > 0) {
            "Pack limits are positive, the total at least one file."
        }
    }

    @SculkExperimental
    public companion object {
        /** 8 MiB. */
        public const val DEFAULT_MAX_FILE_BYTES: Long = 8L * 1024 * 1024

        /** 250 MiB, what the client downloads at most (a number from memory, not read in the client: UNVERIFIED). */
        public const val DEFAULT_MAX_TOTAL_BYTES: Long = 250L * 1024 * 1024

        /** 65 536 files, the cap `sculk-resourcepack` reads a zip with. */
        public const val DEFAULT_MAX_FILES: Int = 65_536

        /** 8 MiB a file, 250 MiB in all and 65 536 files. */
        public val DEFAULT: PackLimits = PackLimits()

        /** Whether [path] is a safe pack path: relative, `/`-separated, no empty, `.` or `..` segment, no backslash. */
        public fun isSafePath(path: String): Boolean = path.isNotEmpty() && path.length <= MAX_PATH && !path.startsWith('/') &&
            '\\' !in path && ':' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

        private const val MAX_PATH = 512
    }
}

/** A built pack: its files by path, sorted, and the glyphs it draws. `pack.mcmeta` is the caller's to add. */
@SculkExperimental
public class BuiltPack(files: Map<String, ByteArray>, public val glyphs: GlyphManifest) {
    /** Every file by path, sorted by path. Copies: changing one changes nothing here. */
    public val files: Map<String, ByteArray> get() = stored.mapValues { it.value.copyOf() }

    private val stored: Map<String, ByteArray> = files.toSortedMap().mapValues { it.value.copyOf() }

    /** The file at [path], copied, or null. */
    public fun read(path: String): ByteArray? = stored[path]?.copyOf()

    /** Every path, sorted. */
    public val paths: List<String> get() = stored.keys.toList()

    override fun toString(): String = "BuiltPack(${stored.size} files, ${glyphs.glyphs.size} glyphs)"
}

/**
 * Describes a pack in code: item model definitions, models, textures, atlases, fonts and glyphs, equipment,
 * sounds and language files. Each method writes its file through the JSON serializer at its resource id's
 * path, so no id can escape its directory and no value can break the JSON. A path given twice with different
 * content throws [IllegalArgumentException], as do invalid ids; [build] fails with [SculkFailure.InvalidInput]
 * on what depends on the files' contents (a glyph texture that is missing or not a PNG, a file or the pack
 * over [limits]). Not thread-safe: build a pack on one thread.
 *
 * Glyphs are drawn in [glyphFont] (`<namespace>:glyphs` by default), given characters from U+E000 in name
 * order, so the same glyphs always get the same characters.
 */
@SculkExperimental
public class PackBuilder(
    /** The namespace glyphs, sounds and language files default to. */
    public val namespace: String,
    public val limits: PackLimits = PackLimits.DEFAULT,
) {
    init {
        require(ResourceId.isNamespace(namespace)) { "'$namespace' is not a namespace." }
    }

    private val files = LinkedHashMap<String, ByteArray>()
    private val sounds = LinkedHashMap<String, LinkedHashMap<String, SoundEvent>>()
    private val languages = LinkedHashMap<Pair<String, String>, LinkedHashMap<String, String>>()
    private val glyphs = LinkedHashMap<String, GlyphSpec>()
    private var shift = false

    /** The font glyphs are drawn in. */
    public var glyphFont: ResourceId = ResourceId.of(namespace, "glyphs")

    /** Adds the item model definition [id], `assets/<namespace>/items/<path>.json`, for the `item_model` component. */
    public fun itemModel(id: ResourceId, definition: ItemModelDefinition): PackBuilder =
        json(id.file("items", ".json"), definition.toJsonValue())

    /** Adds the model file [id], `assets/<namespace>/models/<path>.json`. */
    public fun model(id: ResourceId, model: ModelFile): PackBuilder = json(id.file("models", ".json"), model.toJsonValue())

    /**
     * Adds the texture [id] (no extension), `assets/<namespace>/textures/<path>.png`, with its [meta] when given.
     * [png] must be a PNG of at most 8192 pixels a side, or this throws [IllegalArgumentException].
     */
    public fun texture(id: ResourceId, png: ByteArray, meta: TextureMeta? = null): PackBuilder {
        val size = Png.size(png)
        require(size != null && size.first in 1..Png.MAX_SIDE && size.second in 1..Png.MAX_SIDE) {
            "Texture $id is not a PNG of at most ${Png.MAX_SIDE} pixels a side."
        }
        put(id.file("textures", ".png"), png)
        if (meta != null) json(id.file("textures", ".png.mcmeta"), meta.json)
        return this
    }

    /** Adds the atlas [id], `assets/<namespace>/atlases/<path>.json`. */
    public fun atlas(id: ResourceId, atlas: Atlas): PackBuilder = json(id.file("atlases", ".json"), atlas.toJsonValue())

    /** Adds the font [id], `assets/<namespace>/font/<path>.json`. */
    public fun font(id: ResourceId, font: Font): PackBuilder = json(id.file("font", ".json"), font.toJsonValue())

    /** Adds the equipment model [id] for `equippable.asset_id`, `assets/<namespace>/equipment/<path>.json`. */
    public fun equipment(id: ResourceId, model: EquipmentModel): PackBuilder = json(id.file("equipment", ".json"), model.toJsonValue())

    /** Adds the sound event [event] (`ui.click`) to the `sounds.json` of [namespace]. */
    public fun sound(event: String, definition: SoundEvent, namespace: String = this.namespace): PackBuilder {
        require(ResourceId.isNamespace(namespace) && ResourceId.isPath(event)) { "'$namespace:$event' is not a sound event id." }
        val events = sounds.getOrPut(namespace) { LinkedHashMap() }
        require(
            events[event]?.toJsonValue()?.let {
                it == definition.toJsonValue()
            } != false,
        ) { "Sound event $namespace:$event is defined twice." }
        events[event] = definition
        return this
    }

    /** Adds the Ogg Vorbis file [id] (no extension), `assets/<namespace>/sounds/<path>.ogg`. */
    public fun soundFile(id: ResourceId, ogg: ByteArray): PackBuilder {
        require(ogg.size >= OGG.size && ogg.copyOf(OGG.size).contentEquals(OGG)) { "Sound $id is not an Ogg file." }
        return put(id.file("sounds", ".ogg"), ogg)
    }

    /** Adds [language]'s entries to `assets/<namespace>/lang/<locale>.json`; a key given twice with different text throws. */
    public fun language(language: Language, namespace: String = this.namespace): PackBuilder {
        require(ResourceId.isNamespace(namespace)) { "'$namespace' is not a namespace." }
        val entries = languages.getOrPut(namespace to language.locale) { LinkedHashMap() }
        language.entries.forEach { (key, text) ->
            require(entries[key]?.let { it == text } != false) { "Translation $key in ${language.locale} is defined twice." }
            entries[key] = text
        }
        return this
    }

    /** Adds the glyph [spec]; its texture must be in the pack by [build]. */
    public fun glyph(spec: GlyphSpec): PackBuilder {
        require(spec.name !in glyphs) { "Glyph ${spec.name} is defined twice." }
        require(glyphs.size < MAX_GLYPHS) { "A pack draws at most $MAX_GLYPHS glyphs." }
        glyphs[spec.name] = spec
        return this
    }

    /** Adds the [ShiftFont] that `<shift:N>` draws with. */
    public fun shiftFont(): PackBuilder {
        shift = true
        return this
    }

    /** Adds the file [path] as it is, for what the typed methods do not cover; an unsafe path throws. */
    public fun file(path: String, bytes: ByteArray): PackBuilder {
        require(PackLimits.isSafePath(path)) { "'$path' is not a safe pack path." }
        require(path != "pack.mcmeta") { "pack.mcmeta is written by whoever serves the pack, from its formats." }
        return put(path, bytes)
    }

    /** The pack, or a failure naming the first glyph or limit problem. */
    public fun build(): SculkResult<BuiltPack> {
        val out = LinkedHashMap(files)
        fun add(path: String, value: JsonValue): SculkFailure? {
            val bytes = value.toBytes()
            val existing = out[path]
            if (existing != null && !existing.contentEquals(bytes)) return SculkFailure.InvalidInput(path, "one definition", "two")
            out[path] = bytes
            return null
        }
        sounds.forEach { (space, events) ->
            add("assets/$space/sounds.json", JsonObject(events.mapValues { it.value.toJsonValue() }))?.let { return it }
        }
        languages.forEach { (key, entries) ->
            add("assets/${key.first}/lang/${key.second}.json", Language(key.second, entries).toJsonValue())?.let { return it }
        }
        if (shift) add(ShiftFont.ID.file("font", ".json"), ShiftFont.font().toJsonValue())?.let { return it }
        val entries = ArrayList<GlyphEntry>()
        if (glyphs.isNotEmpty()) {
            val providers = ArrayList<FontProvider>()
            glyphs.values.sortedBy { it.name }.forEachIndexed { index, spec ->
                val path = "assets/${spec.texture.namespace}/textures/${spec.texture.path}"
                val png = out[path] ?: return SculkFailure.InvalidInput(path, "the texture of glyph ${spec.name}", "no such file")
                val advance = Png.advance(png, spec.height)
                    ?: return SculkFailure.InvalidInput(path, "a PNG of at most ${Png.MAX_SIDE} pixels a side", "something else")
                val character = String(Character.toChars(FIRST_GLYPH + index))
                providers += FontProvider.Bitmap(spec.texture, spec.ascent, listOf(character), spec.height)
                entries += GlyphEntry(spec.name, glyphFont, character, advance)
            }
            add(glyphFont.file("font", ".json"), Font(providers).toJsonValue())?.let { return it }
        }
        if (out.size > limits.maxFiles) return SculkFailure.InvalidInput("pack", "at most ${limits.maxFiles} files", "${out.size}")
        out.entries.firstOrNull { it.value.size > limits.maxFileBytes }?.let { (path, bytes) ->
            return SculkFailure.InvalidInput(path, "at most ${limits.maxFileBytes} bytes", "${bytes.size}")
        }
        val total = out.values.sumOf { it.size.toLong() }
        if (total > limits.maxTotalBytes) return SculkFailure.InvalidInput("pack", "at most ${limits.maxTotalBytes} bytes", "$total")
        return SculkResult.success(BuiltPack(out, GlyphManifest(entries, if (shift) ShiftFont.ID else null)))
    }

    private fun json(path: String, value: JsonValue): PackBuilder = put(path, value.toBytes())

    private fun put(path: String, bytes: ByteArray): PackBuilder {
        val existing = files[path]
        require(existing == null || existing.contentEquals(bytes)) { "$path is written twice with different content." }
        files[path] = bytes.copyOf()
        return this
    }

    private companion object {
        val OGG = "OggS".toByteArray(Charsets.US_ASCII)
        const val FIRST_GLYPH = 0xE000

        // U+E000 to U+F7FF; the shift font starts at U+F801.
        const val MAX_GLYPHS = 0x1800
    }
}
