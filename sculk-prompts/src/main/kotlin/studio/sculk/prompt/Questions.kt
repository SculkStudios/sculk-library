package studio.sculk.prompt

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.text.Text
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Where a [Prompts] can ask, in the order it tries them by default. */
@SculkExperimental
public enum class PromptSurface {
    /**
     * A Bedrock form, for players on Bedrock Edition through Geyser and Floodgate: text, confirm and choose, drawn
     * natively by their client. Asks only Bedrock players, and only where Floodgate is installed and the plugin
     * shades `sculk-prompts-floodgate`; everyone else goes on to the next surface.
     */
    BEDROCK_FORM,

    /** A dialog, on every supported version but 1.21.4: text, confirm and choose. */
    DIALOG,

    /** An anvil's rename field: text of at most [ANVIL_MAX_LENGTH] characters. */
    ANVIL,

    /** A sign only the player sees, on every supported version but 1.21.4: text on its top line. */
    SIGN,

    /** A chest menu: confirm and choose. */
    MENU,

    /** Chat, everywhere: text of at most 256 characters, and confirm and choose as clickable lines. */
    CHAT,
    ;

    @SculkExperimental
    public companion object {
        /** The longest name an anvil takes. */
        public const val ANVIL_MAX_LENGTH: Int = 50

        /** The longest message a client sends. */
        public const val CHAT_MAX_LENGTH: Int = 256
    }
}

/**
 * A question a [Prompts] asks: a trusted [title] template with [values] as placeholders never parsed as markup.
 * The ask ends with [studio.sculk.task.Answer.Reason.TIMED_OUT] once [timeout] passes on any surface.
 */
@SculkExperimental
public sealed class PromptQuestion<out T>(public val title: String, values: Map<String, Any?>, public val timeout: Duration) {
    /** Placeholders for every template of the question. */
    public val values: Map<String, Any?> = values.toMap()

    init {
        require(timeout.isPositive()) { "a question needs a positive timeout, not $timeout" }
    }
}

/** Asks for one line of text; build one with [textQuestion]. */
@SculkExperimental
public class TextQuestion internal constructor(
    title: String,
    values: Map<String, Any?>,
    timeout: Duration,
    /** What the field holds when it opens. */
    public val initial: String,
    /** The longest answer taken. */
    public val maxLength: Int,
    /** Whether an empty or blank answer is taken. */
    public val allowEmpty: Boolean,
    /** The label beside the dialog's field; empty for none. */
    public val label: String,
    /** The dialog button that answers. */
    public val submit: String,
    /** The dialog button that cancels. */
    public val cancel: String,
    private val check: (String) -> String?,
) : PromptQuestion<String>(title, values, timeout) {
    init {
        require(maxLength in 1..MAX_LENGTH) { "a text answer is 1 to $MAX_LENGTH characters long, not $maxLength" }
        require(initial.length <= maxLength) { "the initial text is longer than maxLength" }
    }

    /**
     * Why [answer] is refused, as a template in which the answer is `<text>`, or null to take it. Every surface
     * applies the same rule, so an answer is accepted or refused whichever one asked.
     */
    public fun problem(answer: String): String? = when {
        answer.length > maxLength -> "<danger>At most $maxLength characters."
        !allowEmpty && answer.isBlank() -> "<danger>Type an answer."
        else -> check(answer)
    }

    @SculkExperimental
    public companion object {
        /** The longest answer any question takes; a dialog takes it, anvils and chat less. */
        public const val MAX_LENGTH: Int = 32_767
    }
}

/** Asks yes or no; build one with [confirmQuestion]. */
@SculkExperimental
public class ConfirmQuestion internal constructor(
    title: String,
    values: Map<String, Any?>,
    timeout: Duration,
    /** A line under the title, such as what is about to be deleted; null for none. */
    public val body: String?,
    /** The button that answers true. */
    public val yes: String,
    /** The button that answers false. */
    public val no: String,
) : PromptQuestion<Boolean>(title, values, timeout)

/** One option of a [ChoiceQuestion]: [label] shows it, and [icon], when given, stands for it in a menu. */
@SculkExperimental
public class PromptOption<out T> internal constructor(public val value: T, public val label: Component, public val icon: ItemSpec?)

/** Asks for one of several options; build one with [choiceQuestion]. */
@SculkExperimental
public class ChoiceQuestion<out T> internal constructor(
    title: String,
    values: Map<String, Any?>,
    timeout: Duration,
    options: List<PromptOption<T>>,
    /** The dialog button that answers the option selected. */
    public val choose: String,
    /** The dialog button that cancels. */
    public val cancel: String,
    /**
     * Text above the options, a trusted template rendered with [values], such as a balance or a cooldown: a Bedrock
     * form's content, a dialog's body, a menu's info item and a line in chat; null for none.
     */
    public val body: String? = null,
) : PromptQuestion<T>(title, values, timeout) {
    /** The options, in the order they are shown. */
    public val options: List<PromptOption<T>> = options.toList()

    init {
        require(this.options.isNotEmpty()) { "a choice needs at least one option" }
    }
}

/** Builds a [TextQuestion]; see [textQuestion]. */
@SculkExperimental
public class TextQuestionBuilder internal constructor(private val title: String) {
    private var check: (String) -> String? = { null }

    /** Placeholders for the title and every message, never parsed as markup. */
    public var values: Map<String, Any?> = emptyMap()

    /** How long the player has to answer. */
    public var timeout: Duration = 2.minutes

    /** What the field holds when it opens, plain text. */
    public var initial: String = ""

    /** The longest answer taken, 1 to [TextQuestion.MAX_LENGTH]: up to 50 an anvil can ask it, up to 256 chat can. */
    public var maxLength: Int = 32

    /** Whether an empty or blank answer is taken. */
    public var allowEmpty: Boolean = false

    /** The label beside the dialog's field. */
    public var label: String = ""

    /** The dialog button that answers. */
    public var submit: String = "<success>Done"

    /** The dialog button that cancels. */
    public var cancel: String = "<danger>Cancel"

    /**
     * A rule for the answer: null takes it, and a template is shown while the player cannot answer with what
     * they typed, in which the answer is `<text>`, a placeholder never parsed as markup. Runs on any thread.
     */
    public fun check(rule: (String) -> String?) {
        check = rule
    }

    internal fun build(): TextQuestion = TextQuestion(title, values, timeout, initial, maxLength, allowEmpty, label, submit, cancel, check)
}

/** Builds a [ConfirmQuestion]; see [confirmQuestion]. */
@SculkExperimental
public class ConfirmQuestionBuilder internal constructor(private val title: String) {
    /** Placeholders for every template of the question, never parsed as markup. */
    public var values: Map<String, Any?> = emptyMap()

    /** How long the player has to answer. */
    public var timeout: Duration = 2.minutes

    /** A line under the title; null for none. */
    public var body: String? = null

    /** The button that answers true. */
    public var yes: String = "<success>Confirm"

    /** The button that answers false. */
    public var no: String = "<danger>Cancel"

    internal fun build(): ConfirmQuestion = ConfirmQuestion(title, values, timeout, body, yes, no)
}

/** Builds a [ChoiceQuestion]; see [choiceQuestion]. */
@SculkExperimental
public class ChoiceQuestionBuilder<T> internal constructor(private val title: String) {
    private val options = mutableListOf<(Text) -> PromptOption<T>>()

    /** Placeholders for the title and [body], never parsed as markup. */
    public var values: Map<String, Any?> = emptyMap()

    /** How long the player has to answer. */
    public var timeout: Duration = 2.minutes

    /** Text above the options, a trusted template; null for none. See [ChoiceQuestion.body]. */
    public var body: String? = null

    /** The dialog button that answers the option selected. */
    public var choose: String = "<success>Choose"

    /** The dialog button that cancels. */
    public var cancel: String = "<danger>Cancel"

    /** Offers [value] shown as [label], a trusted template, and as [icon] in a menu when given. */
    public fun option(value: T, label: String, icon: ItemSpec? = null) {
        options += { text -> PromptOption(value, text.render(label), icon) }
    }

    /** Offers [value] shown as [label], such as a name rendered as a placeholder, and as [icon] in a menu when given. */
    public fun option(value: T, label: Component, icon: ItemSpec? = null) {
        options += { PromptOption(value, label, icon) }
    }

    internal fun build(text: Text): ChoiceQuestion<T> =
        ChoiceQuestion(title, values, timeout, options.map { it(text) }, choose, cancel, body)
}

/**
 * A question asking for text:
 *
 * ```kotlin
 * val name = prompts.text(player, textQuestion("<primary>Name your town") {
 *     maxLength = 24
 *     check { if (towns.exists(it)) "<danger><text> is taken" else null }
 * }).getOrNull() ?: return
 * ```
 */
@SculkExperimental
public fun textQuestion(title: String, build: TextQuestionBuilder.() -> Unit = {}): TextQuestion =
    TextQuestionBuilder(title).apply(build).build()

/** A yes or no question; see [Prompts.confirm]. */
@SculkExperimental
public fun confirmQuestion(title: String, build: ConfirmQuestionBuilder.() -> Unit = {}): ConfirmQuestion =
    ConfirmQuestionBuilder(title).apply(build).build()

/**
 * A question offering options, each label a template rendered with [text] or a component:
 *
 * ```kotlin
 * val warp = prompts.choose(player, choiceQuestion<Warp>("<primary>Where to?") {
 *     warps.forEach { option(it, text.render("<name>", "name" to it.name), it.icon) }
 * }).getOrNull() ?: return
 * ```
 */
@SculkExperimental
public fun <T> choiceQuestion(title: String, text: Text = Text.DEFAULT, build: ChoiceQuestionBuilder<T>.() -> Unit): ChoiceQuestion<T> =
    ChoiceQuestionBuilder<T>(title).apply(build).build(text)
