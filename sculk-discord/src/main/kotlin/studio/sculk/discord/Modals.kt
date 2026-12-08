package studio.sculk.discord

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * A form opened in answer to a command or a component interaction, with one to five [components].
 * Its submission arrives as a [ModalSubmitInteraction] carrying [customId].
 */
@SculkExperimental
public class Modal(public val customId: String, public val title: String, components: List<ModalComponent>) {
    public val components: List<ModalComponent> = components.toList()

    /** Every problem Discord would reject this modal for, or the modal itself when there is none. */
    public fun validate(): SculkResult<Modal> = MessageValidator.validate(this)
}

/** What a modal holds at its top: a [Label] around an input, or a [TextDisplay]. */
@SculkExperimental
public sealed interface ModalComponent : DiscordComponent

/** An input a [Label] wraps. */
@SculkExperimental
public sealed interface ModalInput : DiscordComponent {
    public val customId: String
}

/** A title of at most 45 characters and an optional [description] of at most 100 above one [input]. */
@SculkExperimental
public class Label(
    public val label: String,
    public val input: ModalInput,
    public val description: String? = null,
    override val id: Int? = null,
) : ModalComponent

/** Single-line or multi-line. */
@SculkExperimental
public enum class TextInputStyle(internal val wire: Int) {
    SHORT(1),
    PARAGRAPH(2),
}

/** Free text, at most 4000 characters. */
@SculkExperimental
public class TextInput(
    override val customId: String,
    public val style: TextInputStyle = TextInputStyle.SHORT,
    public val minLength: Int? = null,
    public val maxLength: Int? = null,
    public val required: Boolean = true,
    /** Text the field starts with. */
    public val value: String? = null,
    public val placeholder: String? = null,
    override val id: Int? = null,
) : ModalInput

/** One choice of a [RadioGroup] or [CheckboxGroup]. */
@SculkExperimental
public class ChoiceOption(
    public val value: String,
    public val label: String,
    public val description: String? = null,
    public val default: Boolean = false,
)

/** Exactly one of two to ten [options]; submitted as one value, or none when not [required]. */
@SculkExperimental
public class RadioGroup(
    override val customId: String,
    options: List<ChoiceOption>,
    public val required: Boolean = true,
    override val id: Int? = null,
) : ModalInput {
    public val options: List<ChoiceOption> = options.toList()
}

/** Any of one to ten [options], between [minValues] and [maxValues] (all options when null) of them. */
@SculkExperimental
public class CheckboxGroup(
    override val customId: String,
    options: List<ChoiceOption>,
    public val minValues: Int = 1,
    public val maxValues: Int? = null,
    public val required: Boolean = true,
    override val id: Int? = null,
) : ModalInput {
    public val options: List<ChoiceOption> = options.toList()
}

/** One yes-or-no box. It cannot be required; use a one-option [CheckboxGroup] for that. */
@SculkExperimental
public class Checkbox(override val customId: String, public val default: Boolean = false, override val id: Int? = null) : ModalInput
