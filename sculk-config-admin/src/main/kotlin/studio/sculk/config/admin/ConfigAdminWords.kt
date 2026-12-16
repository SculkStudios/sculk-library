@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import kotlinx.serialization.Serializable
import studio.sculk.annotation.SculkExperimental

/**
 * The phrases the chest editor puts in an item's lore, so a plugin or a server owner rewords or translates them. Each is
 * plain text, shown as written and never parsed as markup: its colour comes from the line of [ConfigAdminLines] it is
 * shown on, so a hint is restyled with `lines.hint` and reworded here. An empty hint is left out.
 *
 * ```yaml
 * editor:
 *   words:
 *     open: "Klicken zum Öffnen"
 *     add-step: "Linksklick: +<step>"
 * ```
 */
@SculkExperimental
@Serializable
public data class ConfigAdminWords(
    /** A section, list or map on a page. */
    val open: String = "Click to open",
    /** An entry of a list or map that opens. */
    val openEntry: String = "Left-click to open",
    /** A true or false setting. */
    val switch: String = "Click to switch",
    /** A choice moved forward. */
    val nextChoice: String = "Left-click for the next choice",
    /** A choice moved back. */
    val previousChoice: String = "Right-click for the one before",
    /** A choice picked from the whole list. */
    val listChoices: String = "Shift-click to pick from a list",
    /** An option in that list. */
    val choose: String = "Click to choose",
    /** The option in that list the setting holds now. */
    val chosen: String = "Chosen now",
    /** A number raised by `<step>`. */
    val addStep: String = "Left-click to add <step>",
    /** A number lowered by `<step>`. */
    val takeStep: String = "Right-click to take <step> away",
    /** The larger step, `<step>`, a number moves by. */
    val largeStep: String = "Shift-click for steps of <step>",
    /** A number typed instead. */
    val typeNumber: String = "Press Q to type a value",
    /** A text setting, or an entry that is one value. */
    val type: String = "Click to type a new value",
    /** A secret. */
    val typeSecret: String = "Click to type a new value; leave it empty to keep it",
    /** A text setting too long to type here. */
    val inFile: String = "Edit it in the file",
    /** A section that may be empty and is. */
    val set: String = "Click to set",
    /** A section that may be empty and is not. */
    val clear: String = "Press Q to clear",
    /** A section filled in from an item on the cursor. */
    val dropItem: String = "Drop an item here to fill it in",
    /** A section filled in from the item in the main hand. */
    val handItem: String = "Shift-click to fill it from your hand",
    /** An entry, while arranging. */
    val moveLater: String = "Left-click to move later",
    /** An entry, while arranging. */
    val moveEarlier: String = "Right-click to move earlier",
    /** An entry copied. */
    val duplicate: String = "Shift-click to duplicate",
    /** An entry of a map given another key. */
    val rename: String = "Shift-right-click to rename",
    /** An entry deleted. */
    val delete: String = "Press Q to delete",
    /** `<action>` in `lines.confirm` after a Q press on an entry. */
    val deleteAction: String = "delete",
    /** `<action>` in `lines.confirm` after a Q press on a section that may be empty. */
    val clearAction: String = "clear",
    /** In place of the hints on a setting the file reads from the environment. */
    val fromEnvironment: String = "Set from the environment; edit it in the file.",
    /** In place of the hints on text longer than the server lets a player type. */
    val tooLong: String = "Too long to edit here; edit it in the file.",
    /** Shown for a secret's value. */
    val secret: String = "(secret)",
    /** Shown for a secret's value while a new one waits to be saved. */
    val secretChanged: String = "(changed)",
    /** A number's bounds, `<from>` and `<to>`. */
    val range: String = "From <from> to <to>.",
    /** What a choice may be, `<choices>`. */
    val choices: String = "One of <choices>.",
    /** What a choice with many options may be: the first `<choices>`, and how many `<more>` there are. */
    val manyChoices: String = "One of <choices> and <more> more.",
    /** Text that must not be empty. */
    val notBlank: String = "Must not be empty.",
    /**
     * What a save would refuse, in `lines.problem`: the setting, `<path>`, what belongs there, `<expected>`, and what it
     * holds, `<found>`. The last two are the configuration's own words, as a failed load prints them.
     */
    val problem: String = "<path>: expected <expected>, found <found>.",
    /**
     * In place of [problem], and of the reason in chat, when the `editable` filter keeps something out and the reason may
     * name or quote it: one about such a setting, and any the plugin's own `validate` rules give.
     */
    val problemElsewhere: String = "The configuration refuses this. It may involve a setting this editor leaves out; check the file.",
) {
    @SculkExperimental
    public companion object
}

private val PLACEHOLDER = Regex("<([a-z-]+)>")

/** [this] phrase with [values] written in, in one pass, so a value that looks like a placeholder stays as it is. The result is plain text. */
internal fun String.filled(vararg values: Pair<String, String>): String =
    PLACEHOLDER.replace(this) { match -> values.firstOrNull { it.first == match.groupValues[1] }?.second ?: match.value }
