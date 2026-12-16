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
 * an item for each kind of setting and for each button, and the [lines] its lore is made of. Every item is a
 * [MenuItemConfig]: its material, model, glint and amount always apply, and its name and lore, when given, replace
 * the editor's own.
 *
 * A setting's name and lore are trusted templates with these placeholders, never parsed as markup: `<setting>` its
 * key, `<path>` its dotted path, `<about>` the first sentence of its comment, `<comment>` all of it, up to
 * 2,000 characters, `<current>` the value shown (an unsaved one if there is one), `<saved>` the value in the file,
 * `<bounds>` its range or choices, and `<hint>` every action, with `<hint-0>`, `<hint-1>` and on for each one.
 * A section, a list or a map, and an entry of a list or map, has `<setting>`, `<path>`, `<about>`, `<count>` (its
 * settings or entries), `<unsaved>` (its unsaved changes), `<problem>` (what a save would refuse in it, or nothing)
 * and the hints; an entry also has `<summary-0>` to `<summary-3>`. The save and discard buttons have
 * `<count>`, the number of unsaved changes.
 *
 * ```yaml
 * editor:
 *   rows: 5
 *   toggle-on: { material: lime_candle }
 *   save: { material: emerald_block, name: "<success>Save <count> change(s)" }
 *   filler: { material: black_stained_glass_pane, hide-tooltip: true }
 *   sections:
 *     wheel: { material: clock, name: "<gold>The wheel" }
 *   lines:
 *     hint: "<gray>» <hint>"
 *   words:
 *     open: "Klicken zum Öffnen"
 * ```
 */
@SculkExperimental
@Serializable
public data class ConfigAdminMenuConfig(
    /** Rows of the chest, 2 to 6: every row but the last shows settings or entries, the last the buttons. */
    val rows: Int = 6,
    /** A true or false setting that is on. */
    val toggleOn: MenuItemConfig = MenuItemConfig(material = "lime_dye"),
    /** A true or false setting that is off. */
    val toggleOff: MenuItemConfig = MenuItemConfig(material = "gray_dye"),
    /** A setting with a fixed set of choices, and each choice of the list a shift-click opens. */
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
    /** Returns to the screen above. */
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
    /** A list or a map, which a click opens. */
    val list: MenuItemConfig = MenuItemConfig(material = "bookshelf"),
    /** An entry of a list or map the plugin gives no icon of its own. */
    val entry: MenuItemConfig = MenuItemConfig(material = "paper"),
    /** A section that may be empty and is, which a click sets. */
    val unset: MenuItemConfig = MenuItemConfig(material = "light_gray_dye"),
    /** Adds an entry to the list or map shown. */
    val add: MenuItemConfig = MenuItemConfig(material = "lime_dye", name = "<success>Add an entry"),
    /** Turns on arranging, where left and right clicks move entries. */
    val arrange: MenuItemConfig = MenuItemConfig(
        material = "piston",
        name = "<primary>Arrange",
        lore = listOf("<muted>Off", "<secondary>Click to move entries with left and right clicks"),
    ),
    /** Shown while arranging is on; a click turns it off. */
    val arranging: MenuItemConfig = MenuItemConfig(
        material = "sticky_piston",
        name = "<warning>Arrange",
        lore = listOf("<warning>On", "<secondary>Click to turn it off"),
    ),
    /** The lines a setting's or an entry's lore is made of, when its item has no lore of its own. */
    val lines: ConfigAdminLines = ConfigAdminLines(),
    /** The phrases those lines show, such as what each click does, to reword or translate. */
    val words: ConfigAdminWords = ConfigAdminWords(),
    /**
     * An item for one section, list or map, or an entry that opens, by its path, such as `wheel`, `wheel.rewards` or
     * `wheel.rewards[0]`, in place of [section], [list] or [entry] and of an icon the plugin's [EntryLooks] gives it. A
     * path the file does not have is ignored, whatever its item.
     */
    val sections: Map<String, MenuItemConfig> = emptyMap(),
) {
    @SculkExperimental
    public companion object
}

/**
 * The lines of the chest editor's lore, in the order it shows them: what the setting is ([about]), what it holds
 * ([current], [unsaved], [entries], [unset] and [bounds]), and one [hint] per action. Each is a trusted template
 * with the placeholders [ConfigAdminMenuConfig] lists; an empty one is left out.
 */
@SculkExperimental
@Serializable
public data class ConfigAdminLines(
    /** The first sentence of the comment, `<about>`; a long one is wrapped, each line shown through this template. */
    val about: String = "<muted><about>",
    /** The value, `<current>`, while it is the one in the file. */
    val current: String = "<muted>Current: <value><current>",
    /** The value, `<current>`, while it differs from the file's, `<saved>`. */
    val unsaved: String = "<muted>Current: <warning><current> <muted>(unsaved)",
    /** A list's or a map's size, `<count>`. */
    val entries: String = "<muted><count> entries",
    /** A section's size, `<count>`. */
    val settings: String = "<muted><count> setting(s)",
    /** A section that may be empty and is. */
    val unset: String = "<muted>Not set",
    /** Unsaved changes inside a section, list or entry, `<unsaved>`. */
    val changes: String = "<warning><unsaved> unsaved",
    /** A number's range or a choice's options, `<bounds>`. */
    val bounds: String = "<muted><bounds>",
    /** One line of an entry's summary, `<line>`. */
    val summary: String = "<gray><line>",
    /** What a save would refuse, `<problem>`. */
    val problem: String = "<danger><problem>",
    /** One action, `<hint>`, such as "Left-click to edit". */
    val hint: String = "<secondary><hint>",
    /** Shown in place of the hints after one Q press on what a second deletes or clears, `<action>`: `delete` or `clear`. */
    val confirm: String = "<danger>Press Q again to <action>",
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
    val list: Styled,
    val entry: Styled,
    val unset: Styled,
    val back: ItemSpec,
    val previous: ItemSpec,
    val next: ItemSpec,
    val save: ItemSpec,
    val discard: ItemSpec,
    val add: ItemSpec,
    val arrange: ItemSpec,
    val arranging: ItemSpec,
    val filler: ItemSpec?,
    val lines: ConfigAdminLines,
    val words: ConfigAdminWords,
    val sections: Map<String, Styled>,
)

/**
 * The look [this] describes, each item made by [make]; fails naming the item an operator must fix, or rows outside
 * 2 to 6. An item in [ConfigAdminMenuConfig.sections] that cannot be made fails only for a path the file [has].
 * The server uses [MenuItemConfig.toSpec]; unit tests, which have no registries, pass their own.
 */
internal fun ConfigAdminMenuConfig.resolve(
    has: (String) -> Boolean = { true },
    make: (MenuItemConfig) -> SculkResult<ItemSpec>,
): SculkResult<EditorLook> {
    if (rows !in 2..6) return SculkFailure.InvalidInput("config editor menu rows", "2 to 6", "$rows")
    val made = HashMap<String, ItemSpec>()
    val items = listOf(
        "toggle-on" to toggleOn, "toggle-off" to toggleOff, "choice" to choice, "number" to number, "text" to text,
        "secret" to secret, "locked" to locked, "section" to section, "back" to back, "previous" to previous,
        "next" to next, "save" to save, "discard" to discard, "list" to list, "entry" to entry, "unset" to unset,
        "add" to add, "arrange" to arrange, "arranging" to arranging,
    ) + listOfNotNull(filler?.let { "filler" to it })
    fun failed(key: String, failure: SculkFailure): SculkFailure = if (failure is SculkFailure.InvalidInput) {
        SculkFailure.InvalidInput("config editor menu $key (${failure.location})", failure.expected, failure.received)
    } else {
        failure
    }
    for ((key, item) in items) {
        when (val spec = make(item)) {
            is SculkResult.Success -> made[key] = spec.value
            is SculkFailure -> return failed(key, spec)
        }
    }
    val placed = HashMap<String, Styled>()
    for ((path, item) in sections) {
        when (val spec = make(item)) {
            is SculkResult.Success -> placed[path] = Styled(spec.value, item.name, item.lore)
            is SculkFailure -> if (has(path)) return failed("sections $path", spec)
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
            styled("list", list),
            styled("entry", entry),
            styled("unset", unset),
            made.getValue("back"),
            made.getValue("previous"),
            made.getValue("next"),
            made.getValue("save"),
            made.getValue("discard"),
            made.getValue("add"),
            made.getValue("arrange"),
            made.getValue("arranging"),
            made["filler"],
            lines,
            words,
            placed,
        ),
    )
}
