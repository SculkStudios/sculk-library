package studio.sculk.resourcepack.model

import studio.sculk.annotation.SculkExperimental

/**
 * An item model definition, `assets/<namespace>/items/<id>.json` (1.21.4 and later): what an item whose
 * `item_model` component is that id looks like. Fields at their default are left out, so a definition that
 * uses none of the newer ones reads the same on every client; [oversizedInGui] needs 1.21.6 and
 * [swapAnimationScale] 1.21.11, and older clients ignore them (`PackRules` warns).
 */
@SculkExperimental
public class ItemModelDefinition(
    public val model: ItemModel,
    /** Whether the hand moves down and up when the item in it changes to another with this model. */
    public val handAnimationOnSwap: Boolean = true,
    /** Whether the model may draw outside its slot in a GUI. */
    public val oversizedInGui: Boolean = false,
    /** How fast the swap animation plays. */
    public val swapAnimationScale: Double = 1.0,
) {
    init {
        require(swapAnimationScale.isFinite() && swapAnimationScale > 0) { "swapAnimationScale is positive, not $swapAnimationScale." }
    }

    /** The definition as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject.of(
        "model" to model.toJsonValue(),
        "hand_animation_on_swap" to if (handAnimationOnSwap) null else JsonBoolean.FALSE,
        "oversized_in_gui" to if (oversizedInGui) JsonBoolean.TRUE else null,
        "swap_animation_scale" to if (swapAnimationScale == 1.0) null else swapAnimationScale.json(),
    )
}

/** One node of an item model definition; nodes nest through conditions, selects, ranges and composites. */
@SculkExperimental
public sealed class ItemModel {
    /** The node as JSON. */
    public abstract fun toJsonValue(): JsonObject

    /**
     * A model file, `assets/<namespace>/models/<path>.json`, tinted layer by layer by [tints]. [transformation]
     * (26.1 and later) is the raw JSON of a transformation applied to the model; older clients ignore it.
     */
    @SculkExperimental
    public class Model(public val model: ResourceId, tints: List<Tint> = emptyList(), public val transformation: JsonValue? = null) :
        ItemModel() {
        public val tints: List<Tint> = tints.toList()

        override fun toJsonValue(): JsonObject = JsonObject.of(
            "type" to "minecraft:model".json(),
            "model" to model.toString().json(),
            "tints" to tints.takeIf { it.isNotEmpty() }?.map { it.toJsonValue() }?.json(),
            "transformation" to transformation,
        )
    }

    /** Every model in [models], drawn on top of each other in order. */
    @SculkExperimental
    public class Composite(models: List<ItemModel>) : ItemModel() {
        public val models: List<ItemModel> = models.toList()

        override fun toJsonValue(): JsonObject = JsonObject.of(
            "type" to "minecraft:composite".json(),
            "models" to models.map { it.toJsonValue() }.json(),
        )
    }

    /** [onTrue] or [onFalse] by a boolean [property]. */
    @SculkExperimental
    public class Condition(public val property: ConditionProperty, public val onTrue: ItemModel, public val onFalse: ItemModel) :
        ItemModel() {
        override fun toJsonValue(): JsonObject = JsonObject(
            linkedMapOf<String, JsonValue>("type" to "minecraft:condition".json(), "property" to property.type.json()) +
                property.fields.entries +
                linkedMapOf("on_true" to onTrue.toJsonValue(), "on_false" to onFalse.toJsonValue()),
        )
    }

    /** The first of [cases] whose values contain [property]'s value, or [fallback] (the missing model when null). */
    @SculkExperimental
    public class Select(public val property: SelectProperty, cases: List<SelectCase>, public val fallback: ItemModel? = null) :
        ItemModel() {
        public val cases: List<SelectCase> = cases.toList()

        override fun toJsonValue(): JsonObject = JsonObject(
            linkedMapOf<String, JsonValue>("type" to "minecraft:select".json(), "property" to property.type.json()) +
                property.fields.entries +
                JsonObject.of(
                    "cases" to cases.map { it.toJsonValue() }.json(),
                    "fallback" to fallback?.toJsonValue(),
                ).entries,
        )
    }

    /**
     * The entry with the highest threshold at or below [property]'s value times [scale], or [fallback] below
     * every threshold (the missing model when null).
     */
    @SculkExperimental
    public class RangeDispatch(
        public val property: RangeProperty,
        entries: List<RangeEntry>,
        public val scale: Double = 1.0,
        public val fallback: ItemModel? = null,
    ) : ItemModel() {
        public val entries: List<RangeEntry> = entries.toList()

        init {
            require(scale.isFinite()) { "scale is finite, not $scale." }
        }

        override fun toJsonValue(): JsonObject = JsonObject(
            linkedMapOf<String, JsonValue>("type" to "minecraft:range_dispatch".json(), "property" to property.type.json()) +
                property.fields.entries +
                JsonObject.of(
                    "scale" to if (scale == 1.0) null else scale.json(),
                    "entries" to entries.map { it.toJsonValue() }.json(),
                    "fallback" to fallback?.toJsonValue(),
                ).entries,
        )
    }

    /** A hard-coded renderer such as a chest or a shield, with [base] for particles and transformations. */
    @SculkExperimental
    public class Special(public val model: SpecialModel, public val base: ResourceId) : ItemModel() {
        override fun toJsonValue(): JsonObject = JsonObject.of(
            "type" to "minecraft:special".json(),
            "model" to model.toJsonValue(),
            "base" to base.toString().json(),
        )
    }

    /** Nothing at all. */
    @SculkExperimental
    public data object Empty : ItemModel() {
        override fun toJsonValue(): JsonObject = JsonObject.of("type" to "minecraft:empty".json())
    }

    /** The item a bundle has selected, or nothing. */
    @SculkExperimental
    public data object BundleSelectedItem : ItemModel() {
        override fun toJsonValue(): JsonObject = JsonObject.of("type" to "minecraft:bundle/selected_item".json())
    }
}

/** One case of a [ItemModel.Select]: [model] when the property's value is one of [values]. */
@SculkExperimental
public class SelectCase(values: List<JsonValue>, public val model: ItemModel) {
    public val values: List<JsonValue> = values.toList()

    init {
        require(this.values.isNotEmpty()) { "A select case matches at least one value." }
    }

    /** The case as JSON; one value is written alone, several as a list. */
    public fun toJsonValue(): JsonObject = JsonObject.of(
        "when" to (values.singleOrNull() ?: values.json()),
        "model" to model.toJsonValue(),
    )

    @SculkExperimental
    public companion object {
        /** [model] when the property is any of [values]: strings for `custom_model_data`, `display_context` and most others. */
        public fun of(model: ItemModel, vararg values: String): SelectCase = SelectCase(values.map { it.json() }, model)
    }
}

/** One entry of a [ItemModel.RangeDispatch]. */
@SculkExperimental
public class RangeEntry(public val threshold: Double, public val model: ItemModel) {
    init {
        require(threshold.isFinite()) { "A threshold is finite, not $threshold." }
    }

    /** The entry as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject.of("threshold" to threshold.json(), "model" to model.toJsonValue())
}

/** A boolean property for [ItemModel.Condition]: its [type] and extra [fields]. */
@SculkExperimental
public class ConditionProperty(public val type: String, public val fields: JsonObject = JsonObject(emptyMap())) {
    override fun toString(): String = "ConditionProperty($type)"

    @SculkExperimental
    public companion object {
        /** Whether flag [index] of the item's `custom_model_data` is set. */
        public fun customModelData(index: Int = 0): ConditionProperty = property("custom_model_data", "index" to index.json())

        /** Whether the item is being used, such as a drawn bow. */
        public fun usingItem(): ConditionProperty = property("using_item")

        /** Whether the item is one use from breaking. */
        public fun broken(): ConditionProperty = property("broken")

        /** Whether the item is damaged. */
        public fun damaged(): ConditionProperty = property("damaged")

        /** Whether the item has [component]; with [ignoreDefault], a component equal to the item's default counts as absent. */
        public fun hasComponent(component: ResourceId, ignoreDefault: Boolean = false): ConditionProperty = property(
            "has_component",
            "component" to component.toString().json(),
            "ignore_default" to if (ignoreDefault) JsonBoolean.TRUE else null,
        )

        /** Whether the item's [component] matches [value] (1.21.5 and later: 1.21.4 rejects the whole definition). */
        public fun component(component: ResourceId, value: JsonValue): ConditionProperty =
            property("component", "predicate" to component.toString().json(), "value" to value)

        /** Whether [keybind] (`key.use`) is held. */
        public fun keybindDown(keybind: String): ConditionProperty = property("keybind_down", "keybind" to keybind.json())

        /** Whether the item is in the selected hotbar slot. */
        public fun selected(): ConditionProperty = property("selected")

        /** Whether the item is held by the cursor in an open inventory. */
        public fun carried(): ConditionProperty = property("carried")

        /** Whether the fishing rod's bobber is out. */
        public fun fishingRodCast(): ConditionProperty = property("fishing_rod/cast")

        /** True while the player has picked an item inside the bundle with the scroll wheel. */
        public fun bundleHasSelectedItem(): ConditionProperty = property("bundle/has_selected_item")

        /** Whether the player holds the extended-tooltip key. */
        public fun extendedView(): ConditionProperty = property("extended_view")

        /** Whether the player views through the holder's eyes. */
        public fun viewEntity(): ConditionProperty = property("view_entity")

        private fun property(name: String, vararg fields: Pair<String, JsonValue?>): ConditionProperty =
            ConditionProperty("minecraft:$name", JsonObject.of(*fields))
    }
}

/** A property for [ItemModel.Select]: its [type] and extra [fields]. */
@SculkExperimental
public class SelectProperty(public val type: String, public val fields: JsonObject = JsonObject(emptyMap())) {
    override fun toString(): String = "SelectProperty($type)"

    @SculkExperimental
    public companion object {
        /** String [index] of the item's `custom_model_data`. */
        public fun customModelData(index: Int = 0): SelectProperty = property("custom_model_data", "index" to index.json())

        /** Where the item is drawn: `gui`, `ground`, `fixed`, `head`, hands; `on_shelf` from 1.21.9. */
        public fun displayContext(): SelectProperty = property("display_context")

        /** The holder's main hand, `left` or `right`. */
        public fun mainHand(): SelectProperty = property("main_hand")

        /** What a crossbow is loaded with: `none`, `arrow` or `rocket`. */
        public fun chargeType(): SelectProperty = property("charge_type")

        /** The id of the item's armour trim material. */
        public fun trimMaterial(): SelectProperty = property("trim_material")

        /** The value of [property] in the item's `block_state` component. */
        public fun blockState(property: String): SelectProperty = property("block_state", "block_state_property" to property.json())

        /** The value of [component] (1.21.5 and later: 1.21.4 rejects the whole definition). */
        public fun component(component: ResourceId): SelectProperty = property("component", "component" to component.toString().json())

        /** The dimension the item is in. */
        public fun contextDimension(): SelectProperty = property("context_dimension")

        /** The type of the entity holding the item. */
        public fun contextEntityType(): SelectProperty = property("context_entity_type")

        /** The local time formatted by [pattern] (ICU), in [locale] and [timeZone] when given. */
        public fun localTime(pattern: String, locale: String? = null, timeZone: String? = null): SelectProperty = property(
            "local_time",
            "pattern" to pattern.json(),
            "locale" to locale?.json(),
            "time_zone" to timeZone?.json(),
        )

        private fun property(name: String, vararg fields: Pair<String, JsonValue?>): SelectProperty =
            SelectProperty("minecraft:$name", JsonObject.of(*fields))
    }
}

/** A numeric property for [ItemModel.RangeDispatch]: its [type] and extra [fields]. */
@SculkExperimental
public class RangeProperty(public val type: String, public val fields: JsonObject = JsonObject(emptyMap())) {
    override fun toString(): String = "RangeProperty($type)"

    @SculkExperimental
    public companion object {
        /** Float [index] of the item's `custom_model_data`. */
        public fun customModelData(index: Int = 0): RangeProperty = property("custom_model_data", "index" to index.json())

        /** The item's damage, from 0 to 1 of its maximum when [normalize]. */
        public fun damage(normalize: Boolean = true): RangeProperty =
            property("damage", "normalize" to if (normalize) null else JsonBoolean.FALSE)

        /** The stack size, from 0 to 1 of the maximum when [normalize]. */
        public fun count(normalize: Boolean = true): RangeProperty = property(
            "count",
            "normalize" to if (normalize) null else JsonBoolean.FALSE,
        )

        /** The item's cooldown left, from 0 to 1. */
        public fun cooldown(): RangeProperty = property("cooldown")

        /** How far a crossbow is pulled. */
        public fun crossbowPull(): RangeProperty = property("crossbow/pull")

        /** How long the item has been used, or how long is left when [remaining]. */
        public fun useDuration(remaining: Boolean = false): RangeProperty =
            property("use_duration", "remaining" to if (remaining) JsonBoolean.TRUE else null)

        /** The use time modulo [period] ticks. */
        public fun useCycle(period: Double = 1.0): RangeProperty = property(
            "use_cycle",
            "period" to if (period == 1.0) null else period.json(),
        )

        /** How full a bundle is. */
        public fun bundleFullness(): RangeProperty = property("bundle/fullness")

        /** The time of day from [source] (`daytime`, `moon_phase`, `random`), wobbling like a clock when [wobble]. */
        public fun time(source: String, wobble: Boolean = true): RangeProperty =
            property("time", "source" to source.json(), "wobble" to if (wobble) null else JsonBoolean.FALSE)

        /** The angle to [target] (`spawn`, `lodestone`, `recovery`, `none`), wobbling like a compass when [wobble]. */
        public fun compass(target: String, wobble: Boolean = true): RangeProperty =
            property("compass", "target" to target.json(), "wobble" to if (wobble) null else JsonBoolean.FALSE)

        private fun property(name: String, vararg fields: Pair<String, JsonValue?>): RangeProperty =
            RangeProperty("minecraft:$name", JsonObject.of(*fields))
    }
}

/** A tint source for one layer of an [ItemModel.Model]. */
@SculkExperimental
public class Tint(public val type: String, public val fields: JsonObject = JsonObject(emptyMap())) {
    /** The tint as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject(linkedMapOf<String, JsonValue>("type" to type.json()) + fields.entries)

    override fun toString(): String = "Tint($type)"

    @SculkExperimental
    public companion object {
        /** Always [rgb], `0xRRGGBB`. */
        public fun constant(rgb: Int): Tint = tint("constant", "value" to rgb.json())

        /** The item's `dyed_color`, or [defaultRgb]. */
        public fun dye(defaultRgb: Int): Tint = tint("dye", "default" to defaultRgb.json())

        /** Colour [index] of the item's `custom_model_data`, or [defaultRgb]. */
        public fun customModelData(index: Int = 0, defaultRgb: Int = WHITE): Tint =
            tint("custom_model_data", "index" to index.json(), "default" to defaultRgb.json())

        /** The grass colour at [temperature] and [downfall]. */
        public fun grass(temperature: Double, downfall: Double): Tint =
            tint("grass", "temperature" to temperature.json(), "downfall" to downfall.json())

        /** The average firework explosion colour, or [defaultRgb]. */
        public fun firework(defaultRgb: Int): Tint = tint("firework", "default" to defaultRgb.json())

        /** The potion colour, or [defaultRgb]. */
        public fun potion(defaultRgb: Int): Tint = tint("potion", "default" to defaultRgb.json())

        /** The holder's team colour, or [defaultRgb]. */
        public fun team(defaultRgb: Int): Tint = tint("team", "default" to defaultRgb.json())

        /** The map's colour, or [defaultRgb]. Removed in 26.3; `PackRules` flags it for packs that reach 26.3. */
        public fun mapColor(defaultRgb: Int): Tint = tint("map_color", "default" to defaultRgb.json())

        private const val WHITE = 0xFFFFFF

        private fun tint(name: String, vararg fields: Pair<String, JsonValue?>): Tint = Tint("minecraft:$name", JsonObject.of(*fields))
    }
}

/** The renderer of an [ItemModel.Special]: its [type] and extra [fields]. */
@SculkExperimental
public class SpecialModel(public val type: String, public val fields: JsonObject = JsonObject(emptyMap())) {
    /** The special model as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject(linkedMapOf<String, JsonValue>("type" to type.json()) + fields.entries)

    override fun toString(): String = "SpecialModel($type)"

    @SculkExperimental
    public companion object {
        /** A chest with [texture] (`textures/entity/chest/`), lid open by [openness] from 0 to 1. */
        public fun chest(texture: ResourceId, openness: Double = 0.0): SpecialModel =
            special("chest", "texture" to texture.toString().json(), "openness" to if (openness == 0.0) null else openness.json())

        /** A shulker box with [texture] (`textures/entity/shulker/`). */
        public fun shulkerBox(texture: ResourceId): SpecialModel = special("shulker_box", "texture" to texture.toString().json())

        /** A mob head of [kind] (`skeleton`, `zombie`, `creeper`, `dragon`, `piglin`, `wither_skeleton`, `player`). */
        public fun head(kind: String): SpecialModel = special("head", "kind" to kind.json())

        /** The player head drawn from the item's `profile` component. */
        public fun playerHead(): SpecialModel = special("player_head")

        /** A banner of [color]. */
        public fun banner(color: String): SpecialModel = special("banner", "color" to color.json())

        /** A shield with the item's banner patterns. */
        public fun shield(): SpecialModel = special("shield")

        /** The trident's built-in renderer, which no model file can replace. */
        public fun trident(): SpecialModel = special("trident")

        /** The conduit's built-in renderer, which no model file can replace. */
        public fun conduit(): SpecialModel = special("conduit")

        /** A decorated pot with the item's sherds. */
        public fun decoratedPot(): SpecialModel = special("decorated_pot")

        /** A bed with [texture]. Removed in 26.2; `PackRules` flags it for packs that reach 26.2. */
        public fun bed(texture: ResourceId): SpecialModel = special("bed", "texture" to texture.toString().json())

        /** A standing sign of [woodType]. Removed in 26.2; `PackRules` flags it for packs that reach 26.2. */
        public fun standingSign(woodType: String): SpecialModel = special("standing_sign", "wood_type" to woodType.json())

        /** A hanging sign of [woodType]. Removed in 26.2; `PackRules` flags it for packs that reach 26.2. */
        public fun hangingSign(woodType: String): SpecialModel = special("hanging_sign", "wood_type" to woodType.json())

        private fun special(name: String, vararg fields: Pair<String, JsonValue?>): SpecialModel =
            SpecialModel("minecraft:$name", JsonObject.of(*fields))
    }
}
