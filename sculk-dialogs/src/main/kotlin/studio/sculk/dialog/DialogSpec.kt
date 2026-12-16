@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.dialog

import net.kyori.adventure.key.Key
import org.bukkit.entity.Player
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.item.ItemSpec
import studio.sculk.text.Amounts
import studio.sculk.text.TypedText
import java.math.BigDecimal
import kotlin.math.abs

/** One field of a dialog's form. [key] names it in the [DialogResponse]; [label] is a template. */
@SculkStable
public sealed class DialogInput(public val key: String, public val label: String) {
    init {
        require(KEY.matches(key)) { "input key '$key' must be letters, digits and '_'" }
    }

    /** Free text of at most [maxLength] characters; [lines] above one makes it a text area. */
    @SculkStable
    public class Text(
        key: String,
        label: String,
        public val initial: String = "",
        public val maxLength: Int = 32,
        public val lines: Int = 1,
    ) : DialogInput(key, label) {
        init {
            require(maxLength in 1..ABSOLUTE_MAX_LENGTH) { "$key: maxLength must be 1 to $ABSOLUTE_MAX_LENGTH" }
            require(initial.length <= maxLength) { "$key: the initial text is longer than maxLength" }
            require(lines in 1..MAX_LINES) { "$key: lines must be 1 to $MAX_LINES" }
        }
    }

    /** A checkbox. */
    @SculkStable
    public class Toggle(key: String, label: String, public val initial: Boolean = false) : DialogInput(key, label)

    /** A slider over [range] in steps of [step]. */
    @SculkStable
    public class Number(
        key: String,
        label: String,
        public val range: ClosedFloatingPointRange<Float>,
        public val step: Float? = null,
        public val initial: Float? = null,
    ) : DialogInput(key, label) {
        init {
            require(range.start < range.endInclusive) { "Number input '$key' has the empty range $range; give it a start below its end." }
            step?.let { require(it > 0f) { "Number input '$key' has step $it; a step must be above 0." } }
            initial?.let { require(it in range) { "Number input '$key' starts at $it, outside its range $range." } }
        }
    }

    /**
     * An amount typed plainly or compactly, `250`, `1.5k` or `2m`, read exactly by [amounts] and kept
     * from [min] to [max] where given. It shows as a text field holding [initial], in compact form where
     * that reads back as the same amount.
     */
    @SculkExperimental
    public class Amount(
        key: String,
        label: String,
        public val min: BigDecimal? = null,
        public val max: BigDecimal? = null,
        public val initial: BigDecimal? = null,
        public val amounts: Amounts = Amounts.DEFAULT,
    ) : DialogInput(key, label) {
        init {
            require(min == null || max == null || min <= max) { "$key: min $min is above max $max" }
            initial?.let { require(it in this) { "$key: initial must be from min to max" } }
        }

        internal operator fun contains(value: BigDecimal): Boolean = (min == null || value >= min) && (max == null || value <= max)

        /** The most characters the field takes: room for any amount, compact or written out. */
        public val maxLength: Int get() = MAX_AMOUNT_LENGTH

        /** What the field starts with: [initial] written compactly, or in full when compact form would round it. */
        @SculkInternal
        public val initialText: String = initial?.let(::written).orEmpty()

        // Every way to write an amount this long needs about its digits and zeros in characters, so a huge exponent stops here.
        private fun written(amount: BigDecimal): String {
            val exact = amount.stripTrailingZeros()
            val fits = exact.precision() + abs(exact.scale().toLong()) <= 2L * MAX_AMOUNT_LENGTH
            val forms = if (fits) sequenceOf({ amounts.compact(exact) }, { exact.toPlainString() }) else emptySequence()
            val text = forms.mapNotNull { form ->
                try {
                    form()
                } catch (_: ArithmeticException) {
                    // Compact form, where the rounding mode refuses to round.
                    null
                }
            }.firstOrNull { it.length <= MAX_AMOUNT_LENGTH && reads(it, amount) }
            return requireNotNull(text) { "$key: initial $amount cannot be written exactly in $MAX_AMOUNT_LENGTH characters" }
        }

        private fun reads(text: String, amount: BigDecimal): Boolean =
            (amounts.parse(text) as? SculkResult.Success)?.value?.compareTo(amount) == 0
    }

    /** One of [options], given as id to label template; [initial] is an id. */
    @SculkStable
    public class Choice(key: String, label: String, options: List<Pair<String, String>>, public val initial: String? = null) :
        DialogInput(key, label) {
        public val options: List<Pair<String, String>> = options.toList()

        init {
            require(options.isNotEmpty()) { "$key: a choice needs at least one option" }
            require(options.map { it.first }.distinct().size == options.size) { "$key: option ids must differ" }
            initial?.let { id -> require(options.any { it.first == id }) { "$key: initial '$id' is not an option" } }
        }
    }

    private companion object {
        val KEY = Regex("[A-Za-z0-9_]+")
        const val ABSOLUTE_MAX_LENGTH = 32_767
        const val MAX_LINES = 512
        const val MAX_AMOUNT_LENGTH = 64
    }
}

/**
 * A player's answer to a dialog, checked against the spec: a client may send anything, so a value
 * missing, of the wrong kind or outside what the input allows reads as null.
 */
@SculkStable
public class DialogResponse internal constructor(
    public val player: Player,
    private val spec: DialogSpec,
    private val values: Map<String, Any?>,
    button: DialogButton,
) {
    /** The button the player pressed. */
    @SculkExperimental
    public val button: DialogButton = button

    /**
     * What the player typed in the text input [key], plain text and never markup: `§`, control
     * characters and, in an input of one line, line breaks are removed. An initial text left as it was
     * comes back unchanged. Null when it is missing or longer than the input allows. Throws when the
     * dialog has no text input [key].
     */
    public fun text(key: String): String? {
        val input = spec.input<DialogInput.Text>(key)
        val typed = (values[key] as? String)?.takeIf { it.length <= input.maxLength } ?: return null
        return if (typed == input.initial) typed else TypedText.clean(typed, multiline = input.lines > 1)
    }

    /** Whether the checkbox [key] is ticked; null when missing. Throws when the dialog has no toggle [key]. */
    public fun toggle(key: String): Boolean? {
        spec.input<DialogInput.Toggle>(key)
        return values[key] as? Boolean
    }

    /** The slider [key]'s value; null when missing or outside its range. Throws when the dialog has no number input [key]. */
    public fun number(key: String): Float? {
        val input = spec.input<DialogInput.Number>(key)
        return (values[key] as? Float)?.takeIf { it in input.range }
    }

    /**
     * The amount typed in [key], read exactly: `1.5k` is 1500. Null when missing, not an amount or
     * outside the input's range, or longer than the field takes. Throws when the dialog has no amount input [key].
     */
    @SculkExperimental
    public fun amount(key: String): BigDecimal? {
        val input = spec.input<DialogInput.Amount>(key)
        // The client sends any length; a huge number is never handed to the parser.
        val typed = (values[key] as? String)?.takeIf { it.length <= input.maxLength } ?: return null
        return (input.amounts.parse(typed) as? SculkResult.Success)?.value?.takeIf { it in input }
    }

    /** The id of the option chosen in [key]; null when missing or not an option. Throws when the dialog has no choice [key]. */
    public fun choice(key: String): String? {
        val input = spec.input<DialogInput.Choice>(key)
        return (values[key] as? String)?.takeIf { id -> input.options.any { it.first == id } }
    }

    /** What was typed in [input], or null when missing or too long, as [text] reads it; the input must belong to this dialog. */
    @SculkExperimental
    public operator fun get(input: DialogInput.Text): String? = text(own(input).key)

    /** Whether [input] is ticked, or null when missing, as [toggle] reads it; the input must belong to this dialog. */
    @SculkExperimental
    public operator fun get(input: DialogInput.Toggle): Boolean? = toggle(own(input).key)

    /** [input]'s value, or null when missing or out of range, as [number] reads it; the input must belong to this dialog. */
    @SculkExperimental
    public operator fun get(input: DialogInput.Number): Float? = number(own(input).key)

    /** The amount typed in [input], or null when it is not a valid one, as [amount] reads it; the input must belong to this dialog. */
    @SculkExperimental
    public operator fun get(input: DialogInput.Amount): BigDecimal? = amount(own(input).key)

    /** The option chosen in [input], or null when missing, as [choice] reads it; the input must belong to this dialog. */
    @SculkExperimental
    public operator fun get(input: DialogInput.Choice): String? = choice(own(input).key)

    // An input from another dialog may share a key with one of this dialog's; reading it would be a lie.
    private fun <I : DialogInput> own(input: I): I {
        require(spec.inputs.any { it === input }) { "'${input.key}' is an input of another dialog" }
        return input
    }

    override fun toString(): String = "DialogResponse(${player.name}, $values)"
}

/** A button: its [label] template, and what pressing it does. */
@SculkStable
public class DialogButton internal constructor(
    public val label: String,
    public val tooltip: String?,
    action: DialogButtonAction,
    width: Int? = null,
) {
    /** What pressing it does. */
    @SculkExperimental
    public val action: DialogButtonAction = action

    /** Its width in pixels; null leaves the client's default of 150. */
    @SculkExperimental
    public val width: Int? = width

    init {
        width?.let { require(it in 1..MAX_WIDTH) { "a button's width is 1 to $MAX_WIDTH, was $it" } }
    }

    internal val onPress: ((DialogResponse) -> Unit)?
        get() = when (val pressed = action) {
            is DialogButtonAction.Answer -> pressed.onPress
            is DialogButtonAction.Show -> pressed.onPress
            else -> null
        }

    private companion object {
        const val MAX_WIDTH = 1024
    }
}

/**
 * A dialog: a [title], [body] paragraphs, form [inputs] and [buttons], all templates rendered with
 * the theme of the `Dialogs` that shows it. One button makes a notice, two a confirmation where
 * Escape presses the second, more a list of actions. A dialog with [entries] is a list of dialogs,
 * and one of [DialogType.SERVER_LINKS] lists the server's links; either takes at most one button,
 * its exit.
 *
 * Dialogs exist from Minecraft 1.21.6 (Paper 1.21.7). Elsewhere a dialog shows its [fallback] if it
 * has one, and otherwise `Dialogs.show` reports the capability as missing; there is no silent
 * substitute, because what a form becomes without dialogs is a decision only the plugin can make.
 */
@SculkStable
public class DialogSpec internal constructor(
    public val title: String,
    contents: List<DialogBody>,
    inputs: List<DialogInput>,
    buttons: List<DialogButton>,
    public val canCloseWithEscape: Boolean,
    internal val fallback: ((Player) -> Unit)?,
    private val shape: Shape = Shape(),
) {
    /** The client-side fields every dialog type shares, and the list or links a dialog shows instead of buttons. */
    internal class Shape(
        val pause: Boolean = true,
        val afterAction: DialogAfterAction = DialogAfterAction.CLOSE,
        val externalTitle: String? = null,
        val columns: Int = 2,
        val buttonWidth: Int? = null,
        val entries: List<DialogEntry> = emptyList(),
        val serverLinks: Boolean = false,
    )

    /** The paragraphs of the body, as templates; [contents] also holds its items. */
    public val body: List<String> = contents.filterIsInstance<DialogBody.Paragraph>().map { it.template }

    /** Everything above the inputs, paragraphs and items, in order. */
    @SculkExperimental
    public val contents: List<DialogBody> = contents.toList()
    public val inputs: List<DialogInput> = inputs.toList()
    public val buttons: List<DialogButton> = buttons.toList()

    /** Whether the game pauses behind the dialog in single player; on a server it changes only the screen behind. */
    @SculkExperimental
    public val pause: Boolean get() = shape.pause

    /** What the client does after a button that answers the dialog is pressed. */
    @SculkExperimental
    public val afterAction: DialogAfterAction get() = shape.afterAction

    /** The template on a button that opens this dialog, such as in a list or on the pause screen; null uses [title]. */
    @SculkExperimental
    public val externalTitle: String? get() = shape.externalTitle

    /** How many columns of buttons a multi-action dialog, a list or the server links use. */
    @SculkExperimental
    public val columns: Int get() = shape.columns

    /** The width of a list's or the server links' buttons in pixels; null leaves the client's default of 150. */
    @SculkExperimental
    public val buttonWidth: Int? get() = shape.buttonWidth

    /** The dialogs a [DialogType.DIALOG_LIST] opens, in order; empty for any other type. */
    @SculkExperimental
    public val entries: List<DialogEntry> = shape.entries.toList()

    /** How the client lays the dialog out. */
    @SculkExperimental
    public val type: DialogType = when {
        entries.isNotEmpty() -> DialogType.DIALOG_LIST
        shape.serverLinks -> DialogType.SERVER_LINKS
        buttons.size == 1 -> DialogType.NOTICE
        buttons.size == 2 -> DialogType.CONFIRMATION
        else -> DialogType.MULTI_ACTION
    }

    init {
        require(!(entries.isNotEmpty() && shape.serverLinks)) { "a dialog lists dialogs or the server links, not both" }
        if (type == DialogType.DIALOG_LIST || type == DialogType.SERVER_LINKS) {
            require(buttons.size <= 1) { "a ${type.name.lowercase()} dialog takes at most one button, its exit" }
        } else {
            require(buttons.isNotEmpty()) { "a dialog needs at least one button" }
        }
        require(inputs.map { it.key }.distinct().size == inputs.size) { "each input key may appear once" }
        require(buttons.map { it.label }.distinct().size == buttons.size) { "each button label may appear once" }
        require(shape.columns in 1..MAX_COLUMNS) { "columns must be 1 to $MAX_COLUMNS" }
        shape.buttonWidth?.let { require(it in 1..MAX_BUTTON_WIDTH) { "button width must be 1 to $MAX_BUTTON_WIDTH" } }
        // The client refuses a pausing dialog that stays open after a press: nothing would ever unpause it.
        require(!(shape.pause && shape.afterAction == DialogAfterAction.NONE)) { "a dialog that pauses cannot use afterAction NONE" }
        require(entries.size <= MAX_ENTRIES) { "a list shows at most $MAX_ENTRIES dialogs" }
        // A press names its dialog by one entry index, so lists nest one level deep.
        require(entries.none { it is DialogEntry.Inline && it.spec.entries.isNotEmpty() }) { "a list's entries cannot be lists themselves" }
    }

    internal inline fun <reified T : DialogInput> input(key: String): T =
        requireNotNull(inputs.firstOrNull { it.key == key } as? T) { "this dialog has no ${T::class.simpleName} input '$key'" }

    /** The spec a press names: this one, or inline entry [entry] of a list; null when there is no such entry. */
    internal fun pressed(entry: Int?): DialogSpec? = if (entry == null) this else (entries.getOrNull(entry) as? DialogEntry.Inline)?.spec

    /** What [press] pressed in this dialog, or null when the client named a list entry or button it does not have. */
    internal fun pressed(press: DialogPress): Pressed? {
        val spec = pressed(press.entry) ?: return null
        val button = spec.buttons.getOrNull(press.button) ?: return null
        return Pressed(spec, button)
    }

    /** A button of [spec], the dialog itself or the list entry it belongs to. */
    internal class Pressed(val spec: DialogSpec, val button: DialogButton)

    /** The registered dialogs this one lets the client open without the server: its registered entries. */
    internal val registeredEntries: Set<Key>
        get() = entries.mapNotNullTo(HashSet()) { (it as? DialogEntry.Registered)?.key }

    private companion object {
        const val MAX_COLUMNS = 16
        const val MAX_BUTTON_WIDTH = 1024
        const val MAX_ENTRIES = 64
    }
}

/** Marks the dialog DSL so a nested block cannot reach an outer builder by accident. */
@SculkStable
@DslMarker
public annotation class DialogDsl

/** Builds a [DialogSpec]; see [dialog]. */
@SculkStable
@DialogDsl
public class DialogBuilder internal constructor(private val title: String) {
    private val contents = mutableListOf<DialogBody>()
    private val inputs = mutableListOf<DialogInput>()
    private val buttons = mutableListOf<DialogButton>()
    private val entries = mutableListOf<DialogEntry>()
    private var serverLinks = false
    private var fallback: ((Player) -> Unit)? = null

    /** Whether the player can close the dialog with Escape. */
    public var canCloseWithEscape: Boolean = true

    /** Whether the game pauses behind the dialog in single player; a pausing dialog cannot use [DialogAfterAction.NONE]. */
    @SculkExperimental
    public var pause: Boolean = true

    /** What the client does after a button that answers the dialog is pressed. */
    @SculkExperimental
    public var afterAction: DialogAfterAction = DialogAfterAction.CLOSE

    /** The template on a button that opens this dialog, such as in a list; null uses the title. */
    @SculkExperimental
    public var externalTitle: String? = null

    /** How many columns of buttons a multi-action dialog, a list or the server links use. */
    @SculkExperimental
    public var columns: Int = 2

    /** The width of a list's or the server links' buttons in pixels; null leaves the client's default. */
    @SculkExperimental
    public var buttonWidth: Int? = null

    /** Appends paragraphs of text above the inputs, each a template. */
    public fun body(vararg paragraphs: String) {
        paragraphs.forEach { contents += DialogBody.Paragraph(it) }
    }

    /** Appends a paragraph wrapped at [width] pixels. */
    @SculkExperimental
    public fun paragraph(template: String, width: Int = DialogBody.DEFAULT_WIDTH) {
        contents += DialogBody.Paragraph(template, width)
    }

    /** Appends [item] to the body with [description], a template, beside it; see [DialogBody.Item]. */
    @SculkExperimental
    public fun item(
        item: ItemSpec,
        description: String? = null,
        showDecorations: Boolean = true,
        showTooltip: Boolean = true,
        width: Int = DialogBody.DEFAULT_ITEM_SIZE,
        height: Int = DialogBody.DEFAULT_ITEM_SIZE,
    ) {
        contents += DialogBody.Item(item, description, showDecorations, showTooltip, width, height)
    }

    /** Adds [input] as built and returns it, to read the answer with; each input's key may appear once. */
    public fun <I : DialogInput> input(input: I): I {
        inputs += input
        return input
    }

    /** Adds a text input; see [DialogInput.Text]. Read it with [DialogResponse.text]. */
    public fun text(key: String, label: String, initial: String = "", maxLength: Int = 32, lines: Int = 1): DialogInput.Text =
        input(DialogInput.Text(key, label, initial, maxLength, lines))

    /** Adds a checkbox; see [DialogInput.Toggle]. Read it with [DialogResponse.toggle]. */
    public fun toggle(key: String, label: String, initial: Boolean = false): DialogInput.Toggle =
        input(DialogInput.Toggle(key, label, initial))

    /** Adds a slider; see [DialogInput.Number]. Read it with [DialogResponse.number]. */
    public fun number(
        key: String,
        label: String,
        range: ClosedFloatingPointRange<Float>,
        step: Float? = null,
        initial: Float? = null,
    ): DialogInput.Number = input(DialogInput.Number(key, label, range, step, initial))

    /** Adds a field for an amount such as `1.5k`; see [DialogInput.Amount]. Read it with [DialogResponse.amount]. */
    @SculkExperimental
    public fun amount(
        key: String,
        label: String,
        min: BigDecimal? = null,
        max: BigDecimal? = null,
        initial: BigDecimal? = null,
        amounts: Amounts = Amounts.DEFAULT,
    ): DialogInput.Amount = input(DialogInput.Amount(key, label, min, max, initial, amounts))

    /** Adds a choice of options; see [DialogInput.Choice]. Read it with [DialogResponse.choice]. */
    public fun choice(key: String, label: String, options: List<Pair<String, String>>, initial: String? = null): DialogInput.Choice =
        input(DialogInput.Choice(key, label, options, initial))

    /** A button; [onPress] runs on the player's thread with the checked answer. Without it the button only closes the dialog. */
    public fun button(label: String, tooltip: String? = null, onPress: ((DialogResponse) -> Unit)? = null) {
        buttons += DialogButton(label, tooltip, DialogButtonAction.Answer(onPress))
    }

    /** A button [width] pixels wide; otherwise as [button] above. */
    @SculkExperimental
    public fun button(label: String, width: Int, tooltip: String? = null, onPress: ((DialogResponse) -> Unit)? = null) {
        buttons += DialogButton(label, tooltip, DialogButtonAction.Answer(onPress), width)
    }

    /**
     * A button that answers this dialog, runs [onPress] if given, then shows [next] with the same
     * placeholder values and remembers this dialog, so a [backButton] there returns here. Each step is
     * the player's latest showing, so a press of an earlier step, even one a client forges, runs nothing.
     */
    @SculkExperimental
    public fun showButton(label: String, next: DialogSpec, tooltip: String? = null, onPress: ((DialogResponse) -> Unit)? = null) {
        buttons += DialogButton(label, tooltip, DialogButtonAction.Show(DialogEntry.Inline(next), onPress))
    }

    /** As [showButton] above, showing the dialog this plugin registered as [next] (see `registerDialog`). */
    @SculkExperimental
    public fun showButton(label: String, next: Key, tooltip: String? = null, onPress: ((DialogResponse) -> Unit)? = null) {
        buttons += DialogButton(label, tooltip, DialogButtonAction.Show(DialogEntry.Registered(next), onPress))
    }

    /** A button that shows the dialog the player reached this one from through a [showButton], or closes when there is none. */
    @SculkExperimental
    public fun backButton(label: String, tooltip: String? = null) {
        buttons += DialogButton(label, tooltip, DialogButtonAction.Back)
    }

    /** A button that opens [url] in the player's browser after the client asks; the server hears nothing of it. */
    @SculkExperimental
    public fun linkButton(label: String, url: DialogUrl, tooltip: String? = null) {
        buttons += DialogButton(label, tooltip, DialogButtonAction.OpenUrl(url))
    }

    /** As [linkButton] above for an address written in code; throws when [DialogUrl.parse] refuses it. */
    @SculkExperimental
    public fun linkButton(label: String, url: String, tooltip: String? = null) {
        linkButton(label, DialogUrl.of(url), tooltip)
    }

    /** A button that copies [text], at most [MAX_COPY] characters, to the player's clipboard; the server hears nothing of it. */
    @SculkExperimental
    public fun copyButton(label: String, text: String, tooltip: String? = null) {
        require(text.length <= MAX_COPY) { "a copy button copies at most $MAX_COPY characters, not ${text.length}" }
        buttons += DialogButton(label, tooltip, DialogButtonAction.CopyToClipboard(text))
    }

    /**
     * A button that runs [command] as the player who presses it, with their permissions, as if they
     * typed it; see [DialogCommand] for why a value never enters a command any other way.
     */
    @SculkExperimental
    public fun commandButton(label: String, command: DialogCommand, tooltip: String? = null) {
        buttons += DialogButton(label, tooltip, DialogButtonAction.Command(command, suggest = false))
    }

    /** A button that puts [command] in the player's chat box for them to edit and send. */
    @SculkExperimental
    public fun suggestButton(label: String, command: DialogCommand, tooltip: String? = null) {
        buttons += DialogButton(label, tooltip, DialogButtonAction.Command(command, suggest = true))
    }

    /**
     * Lists [spec] as a button that opens it, which makes this a [DialogType.DIALOG_LIST]. The client
     * opens entries without the server, so their buttons answer through this dialog's showing, once.
     * An entry cannot be a list itself.
     */
    @SculkExperimental
    public fun entry(spec: DialogSpec) {
        entries += DialogEntry.Inline(spec)
    }

    /** Lists the dialog registered as [key]; see [entry] above. Its presses count because this list was shown. */
    @SculkExperimental
    public fun entry(key: Key) {
        entries += DialogEntry.Registered(key)
    }

    /** Makes this a [DialogType.SERVER_LINKS] dialog, listing the links the server sent the player. */
    @SculkExperimental
    public fun serverLinks() {
        serverLinks = true
    }

    /** What to show instead on a server without dialogs, such as a chat prompt or a menu. Runs on the player's thread. */
    public fun fallback(show: (Player) -> Unit) {
        fallback = show
    }

    @OptIn(SculkExperimental::class)
    internal fun build(): DialogSpec = DialogSpec(
        title,
        contents,
        inputs,
        buttons,
        canCloseWithEscape,
        fallback,
        DialogSpec.Shape(pause, afterAction, externalTitle, columns, buttonWidth, entries.toList(), serverLinks),
    )

    @SculkExperimental
    public companion object {
        /** The most characters a [copyButton] copies. */
        public const val MAX_COPY: Int = 1024
    }
}

/**
 * Declares a dialog:
 *
 * ```kotlin
 * val rename = dialog("<primary>Rename your home") {
 *     text("name", "New name", maxLength = 24)
 *     toggle("public", "Let others visit")
 *     button("Save") { answer -> homes.rename(answer.player, answer.text("name"), answer.toggle("public") == true) }
 *     button("Cancel")
 * }
 * dialogs.show(player, rename)
 * ```
 */
@SculkStable
public fun dialog(title: String, build: DialogBuilder.() -> Unit): DialogSpec = DialogBuilder(title).apply(build).build()
