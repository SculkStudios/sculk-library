package studio.sculk.dialog.testing

import net.kyori.adventure.key.Key
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.dialog.DialogBody
import studio.sculk.dialog.DialogButtonAction
import studio.sculk.dialog.DialogEntry
import studio.sculk.dialog.DialogResponse
import studio.sculk.dialog.DialogSpec

/**
 * One [DialogSpec] shown to [player], without a server, for tests of what a dialog's buttons do:
 * [press] answers it as the client would and runs the button's handler, and [snapshot] writes the
 * dialog as text for a golden test.
 *
 * ```kotlin
 * val rename = FakeDialog(renameDialog, player)
 * rename.press("Save", mapOf("name" to "Ada"))
 * assertEquals("Ada", pets.name(player))
 * ```
 *
 * Answers are read through [DialogResponse] exactly as on a server, so a value of the wrong kind or
 * out of range reads as null. A handler's failure is thrown from [press] rather than logged. It refuses
 * what never reaches the server: pressing a button that opens a link, copies text or runs a command
 * throws [IllegalArgumentException]. Not thread-safe; drive it from the test's thread.
 */
@SculkExperimental
public class FakeDialog(public val spec: DialogSpec, public val player: Player) {
    /** The answers the presses gave, in order. */
    public val responses: List<DialogResponse> get() = answered.toList()

    /** The dialog the last press showed next, inline; null when it showed none or a registered one. */
    public var next: DialogSpec? = null
        private set

    /** The registered dialog the last press showed next; null when it showed none or an inline one. */
    public var nextKey: Key? = null
        private set

    /** Whether the last press was a `Back` button, which shows the dialog the player came from. */
    public var wentBack: Boolean = false
        private set

    private val answered = mutableListOf<DialogResponse>()

    /**
     * Presses the button labelled [label] with [values] in the inputs, as a client answering would, and
     * returns the answer its handler was given. Throws [IllegalArgumentException] when the dialog has no
     * such button or the button never reaches the server.
     */
    public fun press(label: String, values: Map<String, Any?> = emptyMap()): DialogResponse {
        val button = requireNotNull(spec.buttons.firstOrNull { it.label == label }) {
            "the dialog has no button '$label'; it has ${spec.buttons.map { it.label }}"
        }
        require(button.action.answers) { "'$label' never reaches the server: it is ${button.action::class.simpleName}" }
        val response = DialogResponse(player, spec, values, button)
        button.onPress?.invoke(response)
        answered += response
        val action = button.action
        next = ((action as? DialogButtonAction.Show)?.target as? DialogEntry.Inline)?.spec
        nextKey = ((action as? DialogButtonAction.Show)?.target as? DialogEntry.Registered)?.key
        wentBack = action == DialogButtonAction.Back
        return response
    }

    /**
     * The dialog as text, for a golden test: its type and title, then the body, the inputs and the
     * buttons in order, each as its template.
     */
    public fun snapshot(): String = buildList {
        add("${spec.type.name.lowercase()}: ${spec.title}")
        spec.contents.forEach { part ->
            when (part) {
                is DialogBody.Paragraph -> add("  ${part.template}")
                is DialogBody.Item -> add("  [${part.item}]" + (part.description?.let { " $it" } ?: ""))
            }
        }
        spec.inputs.forEach { add("  ${it::class.simpleName?.lowercase()} ${it.key}: ${it.label}") }
        spec.buttons.forEach { button ->
            val action = button.action
            val leads = when (action) {
                is DialogButtonAction.Answer -> ""

                is DialogButtonAction.Show -> " -> " + when (val target = action.target) {
                    is DialogEntry.Inline -> target.spec.title
                    is DialogEntry.Registered -> target.key.asString()
                }

                DialogButtonAction.Back -> " -> back"

                is DialogButtonAction.OpenUrl -> " -> ${action.url.uri}"

                is DialogButtonAction.CopyToClipboard -> " -> copies"

                is DialogButtonAction.Command -> " -> /${action.command.line}"
            }
            add("  [${button.label}]$leads")
        }
    }.joinToString("\n")

    override fun toString(): String = "FakeDialog(${spec.title}, ${answered.size} answers)"
}
