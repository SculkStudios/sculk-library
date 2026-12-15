@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigField
import studio.sculk.config.ConfigFile
import studio.sculk.dialog.DialogInput
import studio.sculk.dialog.DialogResponse
import studio.sculk.dialog.DialogSpec
import studio.sculk.dialog.dialog

/**
 * The dialog front end of [ConfigAdmin] for one file: one form with each setting [editable] accepts, read when it is
 * built. Save writes what differs from the file through [saves], guarded by each list and map an edited setting lies
 * in as the form showed it, so a setting the form shows by index is never saved onto an entry a change moved there.
 */
internal class DialogEditor(private val file: ConfigFile<*>, editable: (ConfigField) -> Boolean, private val saves: Saves) {
    // Read before the fields: a change between the two reads then refuses the save instead of guarding a list never shown.
    private val held = file.collections()
    private val fields = file.fields().filter(editable)

    /** The form under [title], a trusted template. */
    fun spec(title: String): DialogSpec = dialog("<primary>$title") {
        // A setting read from the environment is left to the file: editing it here would replace the placeholder.
        val fromEnvironment = fields.filter { it.fromEnvironment }.joinToString { it.path }
        if (fromEnvironment.isNotEmpty()) body("<muted>Set from the environment, edit in the file: $fromEnvironment")
        val tooLong = fields.filter { !it.fromEnvironment && !inDialog(it) }.joinToString { it.path }
        if (tooLong.isNotEmpty()) body("<muted>Too long to edit here, edit in the file: $tooLong")
        fields.forEachIndexed { index, field -> if (inDialog(field)) input(input(field, key(index))) }
        button("Save") { answer ->
            val changes = changes(answer)
            saves.save(answer.player, file, changes, guardsOf(held, changes.keys).values.toList())
        }
        button("Cancel")
    }

    private fun input(field: ConfigField, key: String): DialogInput {
        val label = field.path + if (field.secret) " (leave empty to keep)" else ""
        return when (field.kind) {
            ConfigField.Kind.TOGGLE -> if (field.current in SWITCH) {
                DialogInput.Toggle(key, label, field.current == "true")
            } else {
                choice(key, label, SWITCH, field.current)
            }

            ConfigField.Kind.CHOICE -> choice(key, label, field.choices, field.current)

            ConfigField.Kind.WHOLE, ConfigField.Kind.DECIMAL -> {
                val range = sliderRange(field)
                if (range != null) {
                    val whole = field.kind == ConfigField.Kind.WHOLE
                    val bounds = range.start.toFloat()..range.endInclusive.toFloat()
                    DialogInput.Number(
                        key,
                        label,
                        bounds,
                        step = if (whole) 1f else ((range.endInclusive - range.start) / DECIMAL_STEPS).toFloat(),
                        initial = field.current.toFloatOrNull()?.coerceIn(bounds.start, bounds.endInclusive),
                    )
                } else {
                    textInput(key, label, field.current)
                }
            }

            ConfigField.Kind.TEXT -> textInput(key, label, if (field.secret) "" else field.current)
        }
    }

    // A client answers a choice with its first option until the player picks, so a setting that holds none of them, as one
    // that is null does, offers what it holds first: untouched, it stays.
    private fun choice(key: String, label: String, choices: List<String>, current: String): DialogInput {
        val unset = if (current in choices) emptyList() else listOf(current to if (current == "null") "not set" else current)
        return DialogInput.Choice(key, label, unset + choices.map { it to it }, current)
    }

    private fun textInput(key: String, label: String, initial: String): DialogInput =
        DialogInput.Text(key, label, initial, maxLength = checkNotNull(textLimit(initial)) { "$key is too long for a dialog." })

    /** Whether the dialog edits [field]; one it cannot hold is left to the file rather than refused. */
    private fun inDialog(field: ConfigField): Boolean = !field.fromEnvironment && textLimit(field.current) != null

    /** Only what differs from the file, so an untouched secret or slider never rewrites a value. */
    private fun changes(answer: DialogResponse): Map<String, String> = buildMap {
        fields.forEachIndexed { index, field ->
            if (!inDialog(field)) return@forEachIndexed
            val key = key(index)
            val value = when (field.kind) {
                ConfigField.Kind.TOGGLE -> if (field.current in SWITCH) answer.toggle(key)?.toString() else answer.choice(key)
                ConfigField.Kind.CHOICE -> answer.choice(key)
                ConfigField.Kind.WHOLE, ConfigField.Kind.DECIMAL -> numberAnswer(field, answer, key)
                ConfigField.Kind.TEXT -> answer.text(key)?.takeUnless { field.secret && it.isEmpty() }
            } ?: return@forEachIndexed
            if (value != field.current || field.secret) put(field.path, value)
        }
    }

    private fun numberAnswer(field: ConfigField, answer: DialogResponse, key: String): String? {
        if (sliderRange(field) == null) return answer.text(key)
        return answer.number(key)?.let { editedNumber(field.kind, field.current, it) }
    }

    /**
     * The field's bounds when a slider can edit it exactly, otherwise null and it is edited as text: a slider always holds
     * a number, so it would give one to a setting that is null.
     */
    private fun sliderRange(field: ConfigField): ClosedFloatingPointRange<Double>? =
        field.range?.takeIf { field.current.toFloatOrNull() != null && slides(field.kind, it) }

    private fun key(index: Int): String = "f$index"

    private companion object {
        val SWITCH = listOf("true", "false")
    }
}
