@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import org.bukkit.event.inventory.ClickType
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigField
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * What the chest editor can do to the setting a click landed on: stage a new value, which is checked as a save
 * would check it, refuse with a message, or ask the operator to type or pick one. Lives for one click, on the
 * player's thread.
 */
internal interface FieldEdit {
    val field: ConfigField

    /** The value the menu shows: the unsaved one, or the file's. */
    val shown: String

    /** Stages [value] for [field], or tells the operator why it is refused and keeps the old one. */
    fun stage(value: String)

    /** Tells the operator the message [template] picks, a trusted template with [values] as unparsed placeholders. */
    fun refuse(template: (ConfigAdminMessages) -> String, vararg values: Pair<String, Any?>)

    /** Asks the operator to type a value, starting from [initial]; an empty answer is taken only when [allowEmpty]. */
    fun type(initial: String, allowEmpty: Boolean)

    /** Opens the list of the field's choices to pick one from. */
    fun choose()
}

/**
 * How the chest editor shows and edits one kind of setting. A kind of setting gets its editor from [FieldEditors];
 * a setting kind the editor does not know yet gets a new implementation there, and the menu stays as it is.
 */
internal interface FieldEditor {
    /** The item [field] takes from [look] while it shows [shown]. */
    fun style(field: ConfigField, shown: String, look: EditorLook): Styled

    /** What each click does, one line per action, verb first; [typing] says whether the operator can type a value. */
    fun hints(field: ConfigField, typing: Boolean): List<String>

    /** Handles [click] on the setting; a click this editor does not use does nothing. */
    fun click(click: ClickType, edit: FieldEdit)
}

internal object FieldEditors {
    fun of(field: ConfigField): FieldEditor = when (field.kind) {
        ConfigField.Kind.TOGGLE -> ToggleEditor
        ConfigField.Kind.CHOICE -> ChoiceEditor
        ConfigField.Kind.WHOLE, ConfigField.Kind.DECIMAL -> NumberEditor
        ConfigField.Kind.TEXT -> TextEditor
    }

    private object ToggleEditor : FieldEditor {
        override fun style(field: ConfigField, shown: String, look: EditorLook) = if (shown == "true") look.toggleOn else look.toggleOff

        override fun hints(field: ConfigField, typing: Boolean) = listOf("Click to switch")

        override fun click(click: ClickType, edit: FieldEdit) {
            if (click in STEPS) edit.stage((edit.shown != "true").toString())
        }
    }

    private object ChoiceEditor : FieldEditor {
        override fun style(field: ConfigField, shown: String, look: EditorLook) = look.choice

        override fun hints(field: ConfigField, typing: Boolean) =
            listOf("Left-click for the next choice", "Right-click for the one before", "Shift-click to pick from a list")

        override fun click(click: ClickType, edit: FieldEdit) {
            if (click !in STEPS) return
            if (click.isShiftClick) return edit.choose()
            cycle(edit.field.choices, edit.shown, back = click.isRightClick)?.let(edit::stage)
        }
    }

    private object NumberEditor : FieldEditor {
        override fun style(field: ConfigField, shown: String, look: EditorLook) = look.number

        override fun hints(field: ConfigField, typing: Boolean): List<String> {
            val small = step(field, large = false)
            val steps =
                listOf(
                    "Left-click to add $small",
                    "Right-click to take $small away",
                    "Shift-click for steps of ${step(field, large = true)}",
                )
            return if (typing) steps + "Press Q to type a value" else steps
        }

        override fun click(click: ClickType, edit: FieldEdit) {
            when (click) {
                ClickType.DROP, ClickType.CONTROL_DROP -> edit.type(edit.shown, allowEmpty = false)

                in STEPS -> {
                    val down = click.isRightClick
                    val next = nudge(edit.field, edit.shown, down, large = click.isShiftClick)
                    if (next != null) {
                        edit.stage(next)
                    } else {
                        val range = edit.field.range
                        val limit = plain(if (down) range?.start else range?.endInclusive)
                        edit.refuse({ if (down) it.atLeast else it.atMost }, "setting" to edit.field.path, "limit" to limit)
                    }
                }

                else -> Unit
            }
        }
    }

    private object TextEditor : FieldEditor {
        override fun style(field: ConfigField, shown: String, look: EditorLook) = if (field.secret) look.secret else look.text

        override fun hints(field: ConfigField, typing: Boolean) = listOf(
            when {
                !typing -> "Edit it in the file"
                field.secret -> "Click to type a new value; leave it empty to keep it"
                else -> "Click to type a new value"
            },
        )

        override fun click(click: ClickType, edit: FieldEdit) {
            if (click !in STEPS) return
            edit.type(if (edit.field.secret) "" else edit.shown, allowEmpty = true)
        }
    }

    // A double click arrives as a left click and then a double click: taking only these makes it one step.
    val STEPS = setOf(ClickType.LEFT, ClickType.RIGHT, ClickType.SHIFT_LEFT, ClickType.SHIFT_RIGHT)
}

/** The choice after [current] in [choices], or the one before when [back], wrapping around; null when there are none. */
internal fun cycle(choices: List<String>, current: String, back: Boolean): String? {
    if (choices.isEmpty()) return null
    val index = choices.indexOf(current)
    val next = when {
        index < 0 -> if (back) choices.size - 1 else 0
        back -> (index - 1 + choices.size) % choices.size
        else -> (index + 1) % choices.size
    }
    return choices[next]
}

/**
 * [shown] moved one step, ten when [large], down or up, kept in the setting's range and written as plain decimal
 * text; null when it already sits at the bound it moves toward. A step is one for a whole number, a hundredth of the
 * range for a bounded decimal and a tenth for an unbounded one.
 */
internal fun nudge(field: ConfigField, shown: String, down: Boolean, large: Boolean): String? {
    val range = field.range
    val whole = field.kind == ConfigField.Kind.WHOLE
    val change = stepOf(field, large).let { if (down) it.negate() else it }
    val current = shown.toBigDecimalOrNull() ?: range?.start?.let(BigDecimal::valueOf) ?: BigDecimal.ZERO
    var next = current.add(change)
    if (range != null) next = next.max(BigDecimal.valueOf(range.start)).min(BigDecimal.valueOf(range.endInclusive))
    if (whole) next = next.setScale(0, RoundingMode.HALF_UP)
    if (next.compareTo(current) == 0) return null
    return next.stripTrailingZeros().toPlainString()
}

private fun stepOf(field: ConfigField, large: Boolean): BigDecimal {
    val range = field.range
    val unit = when {
        field.kind == ConfigField.Kind.WHOLE -> BigDecimal.ONE
        range != null -> BigDecimal.valueOf((range.endInclusive - range.start) / DECIMAL_STEPS)
        else -> UNBOUNDED_DECIMAL_STEP
    }
    return if (large) unit.multiply(BigDecimal.TEN) else unit
}

private fun step(field: ConfigField, large: Boolean): String = stepOf(field, large).stripTrailingZeros().toPlainString()

/** [value] as a reader expects a number: `54`, not `54.0`; empty for null. */
internal fun plain(value: Double?): String = value?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }.orEmpty()

/** The setting's bounds as one line of lore, or empty when it has none worth saying. */
internal fun bounds(field: ConfigField): String = when (field.kind) {
    ConfigField.Kind.WHOLE, ConfigField.Kind.DECIMAL ->
        field.range?.let { "From ${plain(it.start)} to ${plain(it.endInclusive)}." }.orEmpty()

    ConfigField.Kind.CHOICE -> if (field.choices.size <= SHOWN_CHOICES) {
        "One of ${field.choices.joinToString()}."
    } else {
        "One of ${field.choices.take(SHOWN_CHOICES).joinToString()} and ${field.choices.size - SHOWN_CHOICES} more."
    }

    ConfigField.Kind.TEXT -> if (field.notBlank) "Must not be empty." else ""

    ConfigField.Kind.TOGGLE -> ""
}

/** The first sentence of [comment], for the top line of a setting's lore; empty without a comment. */
internal fun about(comment: List<String>): String {
    val text = comment.joinToString(" ").trim()
    val end = Regex("[.!?](\\s|$)").find(text)?.range?.first ?: return text
    return text.substring(0, end + 1)
}

private const val SHOWN_CHOICES = 6

internal const val DECIMAL_STEPS = 100.0

private val UNBOUNDED_DECIMAL_STEP = BigDecimal("0.1")
