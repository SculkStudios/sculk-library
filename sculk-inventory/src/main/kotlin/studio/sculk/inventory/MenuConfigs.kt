@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.serialization.Serializable
import net.kyori.adventure.key.Key
import org.bukkit.Material
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.CustomItems
import studio.sculk.item.CustomModel
import studio.sculk.item.Heads
import studio.sculk.item.ItemRef
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.text.LegacyText
import studio.sculk.text.Text
import java.util.concurrent.ConcurrentHashMap

/**
 * A menu's look as an operator writes it in a configuration file: the layout, the title, a pattern of symbols and
 * the item each symbol shows, with the name of the action a click runs. Behaviour stays in code: [menuFrom] binds
 * each action name to a handler and refuses a file that names one the plugin does not have.
 *
 * ```yaml
 * shop:
 *   title: "<primary>Shop"
 *   rows: 3
 *   pattern:
 *     - "#########"
 *     - "#  b s  #"
 *     - "#########"
 *   items:
 *     "#": { material: gray_stained_glass_pane, name: " " }
 *     b: { material: emerald, name: "<success>Buy", action: buy }
 *     s: { material: gold_ingot, name: "<warning>Sell", action: sell }
 * ```
 */
@SculkExperimental
@Serializable
public data class MenuConfig(
    /** The title, a trusted template; code passes its values. */
    val title: String = "",
    /** `chest`, `hopper` or `dispenser`. */
    val type: String = "chest",
    /** Rows of a chest, 1 to 6; ignored for the other types. */
    val rows: Int = 3,
    /** One string per row, one symbol per slot; spaces between symbols are ignored, and a symbol with no item is left empty. */
    val pattern: List<String> = emptyList(),
    /** What each symbol shows; a symbol is one character. */
    val items: Map<String, MenuItemConfig> = emptyMap(),
) {
    @SculkExperimental
    public companion object
}

/**
 * One item of a [MenuConfig]: a material and trusted templates, and the [action] a click runs, bound in code. A name
 * or lore line may use legacy `&` colour codes, which are converted; `<tags>` written beside them are kept.
 */
@SculkExperimental
@Serializable
public data class MenuItemConfig(
    /**
     * The material, as its key: `emerald` or `minecraft:emerald`; or a custom item's id, such as `nexo:ruby` or
     * `itemsadder:pack:ruby`, which the overloads of [toSpec] taking [CustomItems] resolve.
     */
    val material: String = "stone",
    val name: String? = null,
    val lore: List<String> = emptyList(),
    val amount: Int = 1,
    val glint: Boolean? = null,
    /** Shows no tooltip at all, as a filler pane wants; written `hide-tooltip`. */
    val hideTooltip: Boolean = false,
    /** An item model key, such as `myplugin:coin`. */
    val model: String? = null,
    /** The name of the action a click runs; null for an item that does nothing. */
    val action: String? = null,
    /**
     * Whose head a `player_head` shows: a player name, a UUID, a skin URL on `textures.minecraft.net`, or the Base64
     * value a head database gives. Never looked up over the network.
     */
    val head: String? = null,
    /** A resource pack's model number, as older packs select models by; written `custom-model-data`. */
    val customModelData: Int? = null,
    /**
     * Shows [name] and [lore] without the lines Minecraft adds for the material; written `hide-vanilla-lines`. The text of
     * a smithing template or a disc fragment cannot be hidden: use `paper` with that item's [model] for those, and see
     * [studio.sculk.item.ItemSpecBuilder.hideVanillaLines] for the others.
     */
    val hideVanillaLines: Boolean = false,
) {
    /**
     * The item this describes, for a plugin that lets operators restyle an item outside a [MenuConfig]. Fails with
     * [SculkFailure.InvalidInput] for an unknown material or a custom item id (which [toSpec] with [CustomItems]
     * resolves), a model that is not a key, a head on another item, or an item a client would refuse. Reads the
     * server's registries: call it once the server has started, on any thread.
     */
    public fun toSpec(): SculkResult<ItemSpec> = spec("menu item", this, { it.isItem }, { it.check() })

    /**
     * The item this describes, as [toSpec] without arguments, with a custom item's id resolved through [resolver]:
     * Nexo, Oraxen, ItemsAdder or the plugin's own, as [CustomItems.create] makes them, dressed in this name, lore,
     * glint and model where they are set. Fails as [CustomItems.create] does for an id nobody knows, and with
     * `ItemsNotLoaded` while the plugin that knows it is still loading. Any thread, once the server has started.
     */
    public fun toSpec(resolver: CustomItems): SculkResult<ItemSpec> =
        spec("menu item", this, { it.isItem }, { it.check() }, custom(resolver))

    /**
     * The item this describes, or [onBroken]'s marker when it cannot be made, so one bad item never fails a whole
     * menu: the reason, with [where] the item is configured, is reported once. [resolver], when given, resolves
     * custom item ids as the overload taking only it does. Build items once per configuration load, not per render.
     */
    public fun toSpec(resolver: CustomItems?, onBroken: BrokenItems, where: String = "menu item"): ItemSpec =
        when (val made = spec(where, this, { it.isItem }, { it.check() }, resolver?.let(::custom))) {
            is SculkResult.Success -> made.value
            is SculkFailure -> onBroken.mark(where, material, made)
        }

    @SculkExperimental
    public companion object
}

/**
 * What a menu shows for a configured item that cannot be made: [marker], whose templates may show the material the
 * configuration named as `<item>`, with the reason handed to [report] once per item and problem, so a menu that
 * redraws every tick reports a bad item once. Thread-safe.
 *
 * ```kotlin
 * val broken = BrokenItems(item(Material.BARRIER) { name = "<danger>Missing <item>" }) { plugin.logger.warning(it) }
 * val icon = config.toSpec(CustomItems(runtime), broken, where = "menus.yml shop.buy")
 * ```
 */
@SculkExperimental
public class BrokenItems(public val marker: ItemSpec, private val report: (String) -> Unit) {
    private val reported = ConcurrentHashMap.newKeySet<String>()

    internal fun mark(where: String, material: String, failure: SculkFailure): ItemSpec {
        val reason = failure.describe()
        if (reported.add("$where\u0000$reason")) report("The menu item at $where cannot be shown, so a marker stands in its place: $reason")
        return marker.with { value("item", material) }
    }

    /** Forgets what was reported, after a reload, so a problem still there is reported again. */
    public fun forget() {
        reported.clear()
    }
}

private fun custom(resolver: CustomItems): (ItemRef) -> SculkResult<ItemSpec> = { ref ->
    when (val made = resolver.create(ref)) {
        is SculkResult.Success -> ItemSpec.from(made.value)
        is SculkFailure -> made
    }
}

/** Binds a [MenuConfig] to code; see [menuFrom]. */
@SculkExperimental
@MenuDsl
public class ConfigMenuBuilder<S : Any> internal constructor() {
    internal val actions = linkedMapOf<String, MenuClick<S>.() -> Unit>()
    internal var titleValues: (S) -> Map<String, Any?> = { emptyMap() }
    internal var extra: MenuBuilder<S>.() -> Unit = {}

    /** Renders the title and item templates. */
    public var text: Text = Text.DEFAULT

    /** Runs [handler] for a click on any item whose `action` is [name]. */
    public fun action(name: String, handler: MenuClick<S>.() -> Unit) {
        require(name.isNotBlank()) { "an action needs a name" }
        actions[name] = handler
    }

    /** The title's placeholders, read from the state and never parsed as markup. */
    public fun title(values: (S) -> Map<String, Any?>) {
        titleValues = values
    }

    /**
     * Everything else the menu does, as in [menu]: a render drawing what the state decides, input slots, close
     * handlers. Its `slots.marked(symbol)` reads the configured pattern; a render draws over the configured items.
     */
    public fun menu(build: MenuBuilder<S>.() -> Unit) {
        extra = build
    }
}

/**
 * The menu [config] describes, with each action name bound by [build]. Fails with [SculkFailure.InvalidInput],
 * naming what an operator must fix, for an unknown type or material, rows outside 1 to 6, a pattern that does not
 * fit the layout, a symbol longer than one character or not in the pattern, an item a client would refuse, or an
 * action no handler is bound to. Throws only for a mistake in [build] itself.
 *
 * ```kotlin
 * val shop = menuFrom<ShopState>(settings.shop) {
 *     title { state -> mapOf("coins" to state.coins) }
 *     action("buy") { update { it.buy() } }
 *     action("sell") { update { it.sell() } }
 * }.getOrElse { failure -> logger.warning(failure.message); return }
 * ```
 */
@SculkExperimental
public fun <S : Any> menuFrom(config: MenuConfig, build: ConfigMenuBuilder<S>.() -> Unit): SculkResult<MenuSpec<S>> =
    menuFrom(config, { it.isItem }, { it.check() }, build)

// Whether a material is an item, and the rest of ItemSpec.check, are registry lookups: unit tests pass their own.
internal fun <S : Any> menuFrom(
    config: MenuConfig,
    isItem: (Material) -> Boolean,
    check: (ItemSpec) -> SculkResult<ItemSpec>,
    build: ConfigMenuBuilder<S>.() -> Unit,
): SculkResult<MenuSpec<S>> {
    val bound = ConfigMenuBuilder<S>().apply(build)
    val layout = when (config.type.lowercase()) {
        "chest" -> if (config.rows in 1..6) MenuLayout.chest(config.rows) else return invalid("rows", "1 to 6", "${config.rows}")
        "hopper" -> MenuLayout.HOPPER
        "dispenser" -> MenuLayout.DISPENSER
        else -> return invalid("type", "chest, hopper or dispenser", config.type)
    }
    val pattern = if (config.pattern.isEmpty()) {
        null
    } else {
        try {
            MenuPattern.parse(layout, config.pattern)
        } catch (problem: IllegalArgumentException) {
            return invalid("pattern", "${layout.size / layout.columns} rows of ${layout.columns} symbols", problem.message.orEmpty())
        }
    }
    val icons = linkedMapOf<Char, Pair<ItemSpec, String?>>()
    for ((symbol, item) in config.items) {
        if (symbol.length != 1) return invalid("items", "one character per symbol", "'$symbol'")
        val char = symbol.single()
        if (pattern?.slots?.containsKey(char) != true) return invalid("items.$symbol", "a symbol the pattern uses", "'$symbol'")
        if (item.action != null && item.action !in bound.actions) {
            return invalid("items.$symbol.action", "one of ${bound.actions.keys.ifEmpty { listOf("no actions") }}", item.action)
        }
        val spec = when (val made = spec("menu config items.$symbol", item, isItem, check)) {
            is SculkResult.Success -> made.value
            is SculkFailure -> return made
        }
        icons[char] = spec to item.action
    }
    return try {
        SculkResult.success(
            menu<S>(layout) {
                text = bound.text
                title(config.title, bound.titleValues)
                if (config.pattern.isNotEmpty()) pattern(*config.pattern.toTypedArray())
                icons.forEach { (symbol, icon) ->
                    val handler = icon.second?.let { bound.actions.getValue(it) }
                    ingredient(symbol, icon.first, handler)
                }
                bound.extra(this)
            },
        )
    } catch (problem: IllegalArgumentException) {
        invalid("menu", "a menu the configuration and the code agree on", problem.message.orEmpty())
    }
}

// Registry lookups (whether a material is an item, ItemSpec.check) and custom items are passed in, so unit tests can.
internal fun spec(
    location: String,
    config: MenuItemConfig,
    isItem: (Material) -> Boolean,
    check: (ItemSpec) -> SculkResult<ItemSpec>,
    custom: ((ItemRef) -> SculkResult<ItemSpec>)? = null,
): SculkResult<ItemSpec> {
    val id = config.material.trim()
    val model = config.model?.let { text ->
        if (!Key.parseable(text)) return SculkFailure.InvalidInput("$location.model", "a key such as myplugin:coin", text)
        Key.key(text)
    }
    val profile = config.head?.let { text ->
        when (val parsed = Heads.parse(text)) {
            is SculkResult.Success -> parsed.value
            is SculkFailure -> return SculkFailure.InvalidInput("$location.head", "a player name, UUID, skin URL or texture", text)
        }
    }
    val base = if (':' in id && !id.startsWith("${Key.MINECRAFT_NAMESPACE}:")) {
        val resolve = custom ?: return SculkFailure.InvalidInput(
            "$location.material",
            "an item material",
            id,
            "A custom item id needs toSpec(CustomItems(runtime)).",
        )
        val ref = when (val parsed = ItemRef.parse(id)) {
            is SculkResult.Success -> parsed.value
            is SculkFailure -> return parsed
        }
        when (val made = resolve(ref)) {
            is SculkResult.Success -> made.value
            is SculkFailure -> return made
        }
    } else {
        val material = Material.matchMaterial(id)
        if (material == null || material in AIR || !isItem(material)) {
            return SculkFailure.InvalidInput("$location.material", "an item material", config.material)
        }
        item(material)
    }
    if (profile != null && base.type != Material.PLAYER_HEAD) {
        return SculkFailure.InvalidInput("$location.head", "a head on a player_head", "a head on ${config.material}")
    }
    return try {
        val spec = base.with {
            config.name?.let { name = template(it) }
            if (config.lore.isNotEmpty()) lore(config.lore.map(::template))
            amount = config.amount
            config.glint?.let { glint = it }
            if (config.hideTooltip) hideTooltip = true
            if (config.hideVanillaLines) hideVanillaLines = true
            model?.let { this.model = it }
            config.customModelData?.let { customModel = CustomModel(floats = listOf(it.toFloat())) }
            profile?.let { this.profile = it }
        }
        check(spec)
    } catch (problem: IllegalArgumentException) {
        SculkFailure.InvalidInput(location, "an item a client accepts", problem.message.orEmpty())
    }
}

// Operators still write `&` codes; a template without one is used as written.
private fun template(text: String): String = if (LegacyText.isLegacy(text)) LegacyText.mixedToTemplate(text) else text

private val AIR = setOf(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR)

private fun <T> invalid(field: String, expected: String, received: String): SculkResult<T> =
    SculkFailure.InvalidInput("menu config $field", expected, received)
