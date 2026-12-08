package studio.sculk.resourcepack.model

import studio.sculk.annotation.SculkExperimental

/**
 * A model file, `assets/<namespace>/models/<path>.json`: a [parent] and the [textures] its variables name,
 * plus [extra] members (`elements`, `display`, `gui_light`) as raw JSON for what a model tool exported.
 */
@SculkExperimental
public class ModelFile(
    public val parent: ResourceId? = null,
    textures: Map<String, ResourceId> = emptyMap(),
    public val extra: JsonObject = JsonObject(emptyMap()),
) {
    /** Texture variable to texture, sorted by variable. */
    public val textures: Map<String, ResourceId> = textures.toSortedMap()

    init {
        this.textures.keys.forEach { require(VARIABLE.matches(it)) { "A texture variable is a-z, 0-9, '_', not '$it'." } }
        require("parent" !in extra.entries && "textures" !in extra.entries) { "parent and textures are fields, not extra members." }
    }

    /** The model as JSON: parent, textures, then [extra] in its order. */
    public fun toJsonValue(): JsonObject = JsonObject(
        JsonObject.of(
            "parent" to parent?.toString()?.json(),
            "textures" to textures.takeIf { it.isNotEmpty() }?.let { map -> JsonObject(map.mapValues { it.value.toString().json() }) },
        ).entries + extra.entries,
    )

    @SculkExperimental
    public companion object {
        private val VARIABLE = Regex("[a-z0-9_]{1,64}")

        /** A flat item model of one texture, `minecraft:item/generated` with `layer0`. */
        public fun generated(texture: ResourceId): ModelFile =
            ModelFile(ResourceId.of("minecraft", "item/generated"), mapOf("layer0" to texture))

        /** A tool held like a sword, `minecraft:item/handheld` with `layer0`. */
        public fun handheld(texture: ResourceId): ModelFile =
            ModelFile(ResourceId.of("minecraft", "item/handheld"), mapOf("layer0" to texture))
    }
}

/** A texture's `.png.mcmeta`: an animation, or blur and clamp, as raw JSON. */
@SculkExperimental
public class TextureMeta(public val json: JsonObject) {
    @SculkExperimental
    public companion object {
        /** An animation of frames [frameTime] ticks each, interpolated when [interpolate]. */
        public fun animation(frameTime: Int, interpolate: Boolean = false): TextureMeta = TextureMeta(
            JsonObject.of(
                "animation" to JsonObject.of(
                    "frametime" to frameTime.json(),
                    "interpolate" to if (interpolate) JsonBoolean.TRUE else null,
                ),
            ),
        )
    }
}

/** An atlas, `assets/<namespace>/atlases/<name>.json`: the sources whose sprites it stitches. */
@SculkExperimental
public class Atlas(sources: List<AtlasSource>) {
    public val sources: List<AtlasSource> = sources.toList()

    /** The atlas as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject.of("sources" to sources.map { it.toJsonValue() }.json())
}

/** One source of an [Atlas]. */
@SculkExperimental
public class AtlasSource(public val type: String, public val fields: JsonObject) {
    /** The source as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject(linkedMapOf<String, JsonValue>("type" to type.json()) + fields.entries)

    override fun equals(other: Any?): Boolean = other is AtlasSource && other.type == type && other.fields == fields

    override fun hashCode(): Int = type.hashCode() * 31 + fields.hashCode()

    override fun toString(): String = "AtlasSource($type)"

    @SculkExperimental
    public companion object {
        /** Every texture under `textures/<source>/` in every namespace, named [prefix] plus its path below that. */
        public fun directory(source: String, prefix: String): AtlasSource =
            AtlasSource("minecraft:directory", JsonObject.of("source" to source.json(), "prefix" to prefix.json()))

        /** The one texture [resource], named [sprite] (its own id when null). */
        public fun single(resource: ResourceId, sprite: ResourceId? = null): AtlasSource = AtlasSource(
            "minecraft:single",
            JsonObject.of("resource" to resource.toString().json(), "sprite" to sprite?.toString()?.json()),
        )

        /** Removes sprites whose namespace and path match the regular expressions [namespace] and [path]. */
        public fun filter(namespace: String? = null, path: String? = null): AtlasSource = AtlasSource(
            "minecraft:filter",
            JsonObject.of("pattern" to JsonObject.of("namespace" to namespace?.json(), "path" to path?.json())),
        )
    }
}

/** A font, `assets/<namespace>/font/<name>.json`: providers in order, the first to define a character wins. */
@SculkExperimental
public class Font(providers: List<FontProvider>) {
    public val providers: List<FontProvider> = providers.toList()

    /** The font as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject.of("providers" to providers.map { it.toJsonValue() }.json())
}

/** One provider of a [Font]. */
@SculkExperimental
public sealed class FontProvider {
    /** The provider as JSON. */
    public abstract fun toJsonValue(): JsonObject

    /**
     * Characters cut from the texture [file] (`namespace:path.png` under `textures/`), a grid of [chars] rows of
     * equal length; `\u0000` leaves a cell unused. Each cell is drawn [height] pixels tall, [ascent] above the baseline.
     */
    @SculkExperimental
    public class Bitmap(public val file: ResourceId, public val ascent: Int, chars: List<String>, public val height: Int = DEFAULT_HEIGHT) :
        FontProvider() {
        public val chars: List<String> = chars.toList()

        init {
            require(this.chars.isNotEmpty()) { "A bitmap provider has at least one row of chars." }
            val width = this.chars.first().codePointCount(0, this.chars.first().length)
            require(
                width > 0 && this.chars.all {
                    it.codePointCount(0, it.length) == width
                },
            ) { "Bitmap rows are of equal, non-zero length." }
            require(ascent <= height) { "The ascent $ascent is at most the height $height." }
            require(file.path.endsWith(".png")) { "A bitmap file is a PNG path with its extension, not '$file'." }
        }

        override fun toJsonValue(): JsonObject = JsonObject.of(
            "type" to "bitmap".json(),
            "file" to file.toString().json(),
            "ascent" to ascent.json(),
            "height" to if (height == DEFAULT_HEIGHT) null else height.json(),
            "chars" to chars.map { it.json() }.json(),
        )
    }

    /** Invisible characters that move the cursor by their advance in pixels, negative included. */
    @SculkExperimental
    public class Space(advances: Map<Int, Double>) : FontProvider() {
        /** Code point to advance, sorted by code point. */
        public val advances: Map<Int, Double> = advances.toSortedMap()

        init {
            this.advances.forEach { (codePoint, advance) ->
                require(Character.isValidCodePoint(codePoint) && advance.isFinite()) { "Bad space advance $codePoint=$advance." }
            }
        }

        override fun toJsonValue(): JsonObject = JsonObject.of(
            "type" to "space".json(),
            "advances" to
                JsonObject(advances.entries.associate { (codePoint, advance) -> String(Character.toChars(codePoint)) to advance.json() }),
        )
    }

    /** A TrueType or OpenType font [file] (under `font/`) drawn at [size], shifted by [shiftX] and [shiftY]. */
    @SculkExperimental
    public class TrueType(
        public val file: ResourceId,
        public val size: Double = DEFAULT_SIZE,
        public val oversample: Double = 1.0,
        public val shiftX: Double = 0.0,
        public val shiftY: Double = 0.0,
        /** Characters this provider leaves to the next one. */
        public val skip: String = "",
    ) : FontProvider() {
        override fun toJsonValue(): JsonObject = JsonObject.of(
            "type" to "ttf".json(),
            "file" to file.toString().json(),
            "size" to size.json(),
            "oversample" to oversample.json(),
            "shift" to listOf(shiftX.json(), shiftY.json()).json(),
            "skip" to skip.takeIf { it.isNotEmpty() }?.json(),
        )
    }

    /** Every provider of the font [id], in place. */
    @SculkExperimental
    public class Reference(public val id: ResourceId) : FontProvider() {
        override fun toJsonValue(): JsonObject = JsonObject.of("type" to "reference".json(), "id" to id.toString().json())
    }

    private companion object {
        const val DEFAULT_HEIGHT = 8
        const val DEFAULT_SIZE = 11.0
    }
}

/**
 * An equipment model, `assets/<namespace>/equipment/<name>.json`, which an item's `equippable` component names
 * by `asset_id`: for each layer type the textures drawn on the wearer, bottom first.
 */
@SculkExperimental
public class EquipmentModel(layers: Map<EquipmentLayerType, List<EquipmentLayer>>) {
    /** Layers by type, in type order. */
    public val layers: Map<EquipmentLayerType, List<EquipmentLayer>> = layers.toSortedMap(
        compareBy {
            it.name
        },
    ).mapValues { it.value.toList() }

    init {
        require(this.layers.values.all { it.isNotEmpty() }) { "Every layer type of an equipment model has at least one layer." }
    }

    /** The texture files the layers need, such as `assets/demo/textures/entity/equipment/humanoid/ruby.png`. */
    public val textureFiles: List<String>
        get() = layers.flatMap { (type, list) ->
            list.filterNot { it.usePlayerTexture }.map { it.texture.withPrefix("entity/equipment/${type.name}/").file("textures", ".png") }
        }

    /** The model as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject.of(
        "layers" to JsonObject(layers.entries.associate { (type, list) -> type.name to list.map { it.toJsonValue() }.json() }),
    )

    @SculkExperimental
    public companion object {
        /** Armour: [texture] on the body (`humanoid`) and [leggings] on the legs (`humanoid_leggings`). */
        public fun armour(texture: ResourceId, leggings: ResourceId = texture): EquipmentModel = EquipmentModel(
            mapOf(
                EquipmentLayerType.HUMANOID to listOf(EquipmentLayer(texture)),
                EquipmentLayerType.HUMANOID_LEGGINGS to listOf(EquipmentLayer(leggings)),
            ),
        )
    }
}

/** Where an [EquipmentLayer] is drawn; [name] is the JSON key and the texture folder. */
@SculkExperimental
public class EquipmentLayerType private constructor(public val name: String) {
    override fun equals(other: Any?): Boolean = other is EquipmentLayerType && other.name == name

    override fun hashCode(): Int = name.hashCode()

    override fun toString(): String = name

    @SculkExperimental
    public companion object {
        private val NAME = Regex("[a-z0-9_]{1,64}")

        /** Helmet, chestplate and boots on players and humanoid mobs. */
        public val HUMANOID: EquipmentLayerType = EquipmentLayerType("humanoid")

        /** Leggings on players and humanoid mobs. */
        public val HUMANOID_LEGGINGS: EquipmentLayerType = EquipmentLayerType("humanoid_leggings")

        /** Elytra. */
        public val WINGS: EquipmentLayerType = EquipmentLayerType("wings")

        /** Wolf armour. */
        public val WOLF_BODY: EquipmentLayerType = EquipmentLayerType("wolf_body")

        /** Horse armour. */
        public val HORSE_BODY: EquipmentLayerType = EquipmentLayerType("horse_body")

        /** Llama carpets. */
        public val LLAMA_BODY: EquipmentLayerType = EquipmentLayerType("llama_body")

        /** The saddle a pig wears. */
        public val PIG_SADDLE: EquipmentLayerType = EquipmentLayerType("pig_saddle")

        /** A layer type this list does not name, such as one a newer version added. */
        public fun of(name: String): EquipmentLayerType {
            require(NAME.matches(name)) { "An equipment layer type is a-z, 0-9, '_', not '$name'." }
            return EquipmentLayerType(name)
        }
    }
}

/**
 * One layer of an [EquipmentModel]: [texture] under `textures/entity/equipment/<layer type>/`, tinted by the
 * item's `dyed_color` when [dyeable] (or [undyedRgb] when it has none), or the player's own cape or elytra
 * texture when [usePlayerTexture].
 */
@SculkExperimental
public class EquipmentLayer(
    public val texture: ResourceId,
    public val dyeable: Boolean = false,
    public val undyedRgb: Int? = null,
    public val usePlayerTexture: Boolean = false,
) {
    /** The layer as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject.of(
        "texture" to texture.toString().json(),
        "dyeable" to if (dyeable) JsonObject.of("color_when_undyed" to undyedRgb?.json()) else null,
        "use_player_texture" to if (usePlayerTexture) JsonBoolean.TRUE else null,
    )
}

/** A sound event in a namespace's `sounds.json`: one of [sounds] is played, picked by weight. */
@SculkExperimental
public class SoundEvent(
    sounds: List<Sound>,
    /** Whether this replaces the event's sounds from packs below instead of adding to them. */
    public val replace: Boolean = false,
    /** The translation key of the subtitle, or null for none. */
    public val subtitle: String? = null,
) {
    public val sounds: List<Sound> = sounds.toList()

    /** The event as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject.of(
        "replace" to if (replace) JsonBoolean.TRUE else null,
        "subtitle" to subtitle?.json(),
        "sounds" to sounds.map { it.toJsonValue() }.json(),
    )
}

/**
 * One sound of a [SoundEvent]: the file `sounds/<path>.ogg` of [name], or with [isEvent] another event's
 * sounds. Fields at their default are left out; a sound with every field at its default is written as its name.
 */
@SculkExperimental
public class Sound(
    public val name: ResourceId,
    public val volume: Double = 1.0,
    public val pitch: Double = 1.0,
    public val weight: Int = 1,
    /** Whether the file is streamed rather than loaded whole: for music and long sounds. */
    public val stream: Boolean = false,
    public val attenuationDistance: Int = DEFAULT_ATTENUATION,
    public val preload: Boolean = false,
    public val isEvent: Boolean = false,
) {
    init {
        require(volume.isFinite() && volume > 0 && pitch.isFinite() && pitch > 0 && weight > 0) {
            "Sound $name: positive volume, pitch, weight."
        }
    }

    /** The sound as JSON. */
    public fun toJsonValue(): JsonValue {
        val fields = JsonObject.of(
            "volume" to if (volume == 1.0) null else volume.json(),
            "pitch" to if (pitch == 1.0) null else pitch.json(),
            "weight" to if (weight == 1) null else weight.json(),
            "stream" to if (stream) JsonBoolean.TRUE else null,
            "attenuation_distance" to if (attenuationDistance == DEFAULT_ATTENUATION) null else attenuationDistance.json(),
            "preload" to if (preload) JsonBoolean.TRUE else null,
            "type" to if (isEvent) "event".json() else null,
        )
        if (fields.entries.isEmpty()) return name.toString().json()
        return JsonObject(linkedMapOf<String, JsonValue>("name" to name.toString().json()) + fields.entries)
    }

    private companion object {
        const val DEFAULT_ATTENUATION = 16
    }
}

/** The language [locale] (`en_us`), as `assets/<namespace>/lang/<locale>.json`: translation key to text. */
@SculkExperimental
public class Language(public val locale: String, entries: Map<String, String>) {
    /** Key to text, sorted by key. */
    public val entries: Map<String, String> = entries.toSortedMap()

    init {
        require(LOCALE.matches(locale)) { "A locale is like en_us, not '$locale'." }
    }

    /** The file as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject(entries.mapValues { it.value.json() })

    private companion object {
        val LOCALE = Regex("[a-z]{2,3}_[a-z0-9]{2,4}")
    }
}
