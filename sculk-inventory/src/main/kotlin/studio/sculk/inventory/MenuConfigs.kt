@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.serialization.Serializable
import net.kyori.adventure.key.Key
import org.bukkit.Material
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.text.Text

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

/** One item of a [MenuConfig]: a material and trusted templates, and the [action] a click runs, bound in code. */
@SculkExperimental
@Serializable
public data class MenuItemConfig(
    /** The material, as its key: `emerald` or `minecraft:emerald`. */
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
) {
    /**
     * The item this describes, for a plugin that lets operators restyle an item outside a [MenuConfig]. Fails with
     * [SculkFailure.InvalidInput] for an unknown material, a model that is not a key, or an item a client would
     * refuse. Reads the server's registries: call it once the server has started, on any thread.
     */
    public fun toSpec(): SculkResult<ItemSpec> = spec("menu item", this, { it.isItem }, { it.check() })

    @SculkExperimental
    public companion object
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

private fun spec(
    location: String,
    config: MenuItemConfig,
    isItem: (Material) -> Boolean,
    check: (ItemSpec) -> SculkResult<ItemSpec>,
): SculkResult<ItemSpec> {
    val material = Material.matchMaterial(config.material)
    if (material == null || material in AIR || !isItem(material)) {
        return SculkFailure.InvalidInput("$location.material", "an item material", config.material)
    }
    val model = config.model?.let { text ->
        if (!Key.parseable(text)) return SculkFailure.InvalidInput("$location.model", "a key such as myplugin:coin", text)
        Key.key(text)
    }
    return try {
        val spec = item(material) {
            name = config.name
            lore(config.lore)
            amount = config.amount
            glint = config.glint
            hideTooltip = config.hideTooltip
            this.model = model
        }
        check(spec)
    } catch (problem: IllegalArgumentException) {
        SculkFailure.InvalidInput(location, "an item a client accepts", problem.message.orEmpty())
    }
}

private val AIR = setOf(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR)

private fun <T> invalid(field: String, expected: String, received: String): SculkResult<T> =
    SculkFailure.InvalidInput("menu config $field", expected, received)
