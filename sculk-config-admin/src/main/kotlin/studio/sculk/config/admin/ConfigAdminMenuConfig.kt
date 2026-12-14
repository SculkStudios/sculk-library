@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import kotlinx.serialization.Serializable
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.inventory.MenuItemConfig
import studio.sculk.item.ItemSpec

/**
 * How a [ConfigAdmin]'s chest menu looks, as an operator writes it in the plugin's own configuration: the rows,
 * and an item for each kind of setting and for each button. Every item is a [MenuItemConfig]: its material, model,
 * glint and amount always apply, and its name and lore, when given, replace the editor's own.
 *
 * A setting's name and lore are trusted templates with these placeholders, never parsed as markup: `<setting>` its
 * key, `<path>` its dotted path, `<current>` the value shown (an unsaved one if there is one), `<saved>` the value
 * in the file, `<bounds>` its range or choices, `<hint>` what a click does, and `<comment>` its comment. A section
 * has `<setting>`, `<path>`, `<count>` (its settings) and `<unsaved>`; the save and discard buttons have `<count>`,
 * the number of unsaved changes.
 *
 * ```yaml
 * editor:
 *   rows: 5
 *   toggle-on: { material: lime_candle }
 *   save: { material: emerald_block, name: "<success>Save <count> change(s)" }
 *   filler: { material: black_stained_glass_pane, hide-tooltip: true }
 * ```
 */
@SculkExperimental
@Serializable
public data class ConfigAdminMenuConfig(
    /** Rows of the chest, 2 to 6: every row but the last shows settings, the last the buttons. */
    val rows: Int = 6,
    /** A true or false setting that is on. */
    val toggleOn: MenuItemConfig = MenuItemConfig(material = "lime_dye"),
    /** A true or false setting that is off. */
    val toggleOff: MenuItemConfig = MenuItemConfig(material = "gray_dye"),
    /** A setting with a fixed set of choices. */
    val choice: MenuItemConfig = MenuItemConfig(material = "comparator"),
    /** A whole or decimal number. */
    val number: MenuItemConfig = MenuItemConfig(material = "clock"),
    /** A text setting. */
    val text: MenuItemConfig = MenuItemConfig(material = "paper"),
    /** A secret, whose value is never shown. */
    val secret: MenuItemConfig = MenuItemConfig(material = "tripwire_hook"),
    /** A setting edited only in the file: one read from the environment, or text too long to type here. */
    val locked: MenuItemConfig = MenuItemConfig(material = "barrier"),
    /** A nested section, which a click opens. */
    val section: MenuItemConfig = MenuItemConfig(material = "chest"),
    /** Returns to the section above. */
    val back: MenuItemConfig = MenuItemConfig(material = "arrow", name = "<primary>Back"),
    /** Shown while an earlier page exists. */
    val previous: MenuItemConfig = MenuItemConfig(material = "arrow", name = "<primary>Previous page"),
    /** Shown while a later page exists. */
    val next: MenuItemConfig = MenuItemConfig(material = "arrow", name = "<primary>Next page"),
    /** Saves every unsaved change. */
    val save: MenuItemConfig = MenuItemConfig(
        material = "lime_concrete",
        name = "<success>Save",
        lore = listOf("<muted><count> unsaved change(s)"),
    ),
    /** Drops every unsaved change; shown while there are some. */
    val discard: MenuItemConfig = MenuItemConfig(
        material = "red_concrete",
        name = "<danger>Discard",
        lore = listOf("<muted>Undo <count> unsaved change(s)"),
    ),
    /** Fills the empty slots of the button row; null leaves them empty. */
    val filler: MenuItemConfig? = MenuItemConfig(material = "gray_stained_glass_pane", hideTooltip = true),
) {
    @SculkExperimental
    public companion object
}

/** An item of the look with the name and lore the operator wrote, null and empty when the editor's own apply. */
internal class Styled(val spec: ItemSpec, val name: String?, val lore: List<String>)

/** A [ConfigAdminMenuConfig] with every item made, checked once per editor shown. */
internal class EditorLook(
    val rows: Int,
    val toggleOn: Styled,
    val toggleOff: Styled,
    val choice: Styled,
    val number: Styled,
    val text: Styled,
    val secret: Styled,
    val locked: Styled,
    val section: Styled,
    val back: ItemSpec,
    val previous: ItemSpec,
    val next: ItemSpec,
    val save: ItemSpec,
    val discard: ItemSpec,
    val filler: ItemSpec?,
)

/**
 * The look [this] describes, each item made by [make]; fails naming the item an operator must fix, or rows outside
 * 2 to 6. The server uses [MenuItemConfig.toSpec]; unit tests, which have no registries, pass their own.
 */
internal fun ConfigAdminMenuConfig.resolve(make: (MenuItemConfig) -> SculkResult<ItemSpec>): SculkResult<EditorLook> {
    if (rows !in 2..6) return SculkFailure.InvalidInput("config editor menu rows", "2 to 6", "$rows")
    val made = HashMap<String, ItemSpec>()
    val items = listOf(
        "toggle-on" to toggleOn, "toggle-off" to toggleOff, "choice" to choice, "number" to number, "text" to text,
        "secret" to secret, "locked" to locked, "section" to section, "back" to back, "previous" to previous,
        "next" to next, "save" to save, "discard" to discard,
    ) + listOfNotNull(filler?.let { "filler" to it })
    for ((key, item) in items) {
        when (val spec = make(item)) {
            is SculkResult.Success -> made[key] = spec.value

            is SculkFailure -> return if (spec is SculkFailure.InvalidInput) {
                SculkFailure.InvalidInput("config editor menu $key (${spec.location})", spec.expected, spec.received)
            } else {
                spec
            }
        }
    }
    fun styled(key: String, item: MenuItemConfig) = Styled(made.getValue(key), item.name, item.lore)
    return SculkResult.success(
        EditorLook(
            rows,
            styled("toggle-on", toggleOn),
            styled("toggle-off", toggleOff),
            styled("choice", choice),
            styled("number", number),
            styled("text", text),
            styled("secret", secret),
            styled("locked", locked),
            styled("section", section),
            made.getValue("back"),
            made.getValue("previous"),
            made.getValue("next"),
            made.getValue("save"),
            made.getValue("discard"),
            made["filler"],
        ),
    )
}
