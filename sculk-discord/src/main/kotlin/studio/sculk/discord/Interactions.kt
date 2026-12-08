package studio.sculk.discord

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.atomic.AtomicBoolean

/** A Discord user as an interaction reports them. */
@SculkExperimental
public class DiscordUser(
    public val id: Snowflake,
    public val name: String,
    public val globalName: String? = null,
    public val bot: Boolean = false,
) {
    /** The name Discord shows: the global display name, or the username. */
    public val displayName: String get() = globalName ?: name

    override fun toString(): String = "DiscordUser($id, $name)"
}

/**
 * How a backend answers one interaction. Sculk calls it at most once for the first answer and
 * validates every message and modal before calling, so a backend never sees an invalid one.
 */
@SculkExperimental
public interface InteractionResponder {
    /** The first answer: [message], seen only by the user when [ephemeral]. Due within 3 seconds of the interaction. */
    public suspend fun reply(message: DiscordMessage, ephemeral: Boolean): SculkResult<Unit>

    /** The first answer when the real one takes longer than 3 seconds: a loading state, only for the user when [ephemeral]. */
    public suspend fun defer(ephemeral: Boolean): SculkResult<Unit>

    /** Replaces the message the component sits on. */
    public suspend fun update(message: DiscordMessage): SculkResult<Unit>

    /** Acknowledges a component press without changing its message now. */
    public suspend fun deferUpdate(): SculkResult<Unit>

    /** Answers by showing [modal]. */
    public suspend fun openModal(modal: Modal): SculkResult<Unit>

    /** Sends another message, only after the first answer and for 15 minutes; seen only by the user when [ephemeral]. */
    public suspend fun followUp(message: DiscordMessage, ephemeral: Boolean): SculkResult<SentMessage>

    /** Replaces the first answer, or the message a deferred update acknowledged; only after the first answer and for 15 minutes. */
    public suspend fun editReply(message: DiscordMessage): SculkResult<Unit>
}

/**
 * Something a user did: a command, a button press, a selection, a modal submission. It must be
 * answered within 3 seconds by one of [reply], [defer] or a subtype's `update` or `openModal`;
 * after that, [followUp] and [editReply] work for 15 minutes. A second first answer fails with
 * [DiscordFailure.InteractionExpired], as does a follow-up before any answer.
 *
 * Interaction payloads are never obfuscated: [channelId] and [guildId] are real even where the bot
 * cannot see the channel.
 *
 * Threading: every member may be called from any thread; the answers suspend on network I/O.
 */
@SculkExperimental
public sealed class Interaction(
    public val id: Snowflake,
    public val user: DiscordUser,
    public val guildId: Snowflake?,
    public val channelId: Snowflake?,
    /** The user's Discord locale, such as `en-US`. */
    public val locale: String?,
    private val responder: InteractionResponder,
    /** The user as a member of [guildId], or null outside a guild, where Discord sends no member. */
    public val member: DiscordMember?,
) {
    private val answered = AtomicBoolean()

    /**
     * Whether the user holds all of [permissions] in this channel; never true outside a guild.
     * `DiscordPermissions.ADMINISTRATORS_ONLY` asks for an administrator.
     */
    public fun hasPermissions(permissions: DiscordPermissions): Boolean = member?.has(permissions) == true

    /** Whether the user holds at least one of [roles]; never true outside a guild. */
    public fun hasAnyRole(roles: Set<Snowflake>): Boolean = member?.roles?.any { it in roles } == true

    /**
     * Whether the user holds all of [permissions]; when not, answers with [denied], visible only to
     * them, if nothing answered yet. Anyone who can see a button can press it, and a command's
     * default permissions are only a default a server can change, so check here before acting.
     */
    public suspend fun requirePermissions(permissions: DiscordPermissions, denied: DiscordMessage = DENIED): Boolean =
        hasPermissions(permissions) || deny(denied)

    /** As [requirePermissions], for holding at least one of [anyOf]. */
    public suspend fun requireRoles(anyOf: Set<Snowflake>, denied: DiscordMessage = DENIED): Boolean = hasAnyRole(anyOf) || deny(denied)

    private suspend fun deny(denied: DiscordMessage): Boolean {
        if (!isAnswered) reply(denied, ephemeral = true)
        return false
    }

    public val isAnswered: Boolean get() = answered.get()

    /** Answers with [message]; only the user sees it when [ephemeral]. */
    public suspend fun reply(message: DiscordMessage, ephemeral: Boolean = false): SculkResult<Unit> =
        checked(message) { first { responder.reply(message, ephemeral) } }

    /** Shows "thinking…" and allows up to 15 minutes for [editReply]. */
    public suspend fun defer(ephemeral: Boolean = false): SculkResult<Unit> = first { responder.defer(ephemeral) }

    /** Another message after the first answer. */
    public suspend fun followUp(message: DiscordMessage, ephemeral: Boolean = false): SculkResult<SentMessage> =
        checked(message) { later { responder.followUp(message, ephemeral) } }

    /** Replaces the first answer, or fills in a deferred one. */
    public suspend fun editReply(message: DiscordMessage): SculkResult<Unit> = checked(message) { later { responder.editReply(message) } }

    protected suspend fun first(answer: suspend () -> SculkResult<Unit>): SculkResult<Unit> {
        if (!answered.compareAndSet(false, true)) return DiscordFailure.InteractionExpired("it was already answered")
        return answer()
    }

    protected suspend fun respondUpdate(message: DiscordMessage): SculkResult<Unit> = checked(message) {
        first { responder.update(message) }
    }

    protected suspend fun respondDeferUpdate(): SculkResult<Unit> = first { responder.deferUpdate() }

    protected suspend fun respondModal(modal: Modal): SculkResult<Unit> = when (val valid = modal.validate()) {
        is SculkFailure -> valid
        is SculkResult.Success -> first { responder.openModal(modal) }
    }

    private suspend fun <T> later(answer: suspend () -> SculkResult<T>): SculkResult<T> {
        if (!answered.get()) return DiscordFailure.InteractionExpired("it has not been answered or deferred yet")
        return answer()
    }

    private suspend fun <T> checked(message: DiscordMessage, send: suspend () -> SculkResult<T>): SculkResult<T> =
        when (val valid = message.validate()) {
            is SculkFailure -> valid
            is SculkResult.Success -> send()
        }
}

/**
 * A user as a member of the guild an interaction came from. [permissions] are what Discord computed
 * for them in the interaction's channel, overwrites included.
 */
@SculkExperimental
public class DiscordMember(roles: Set<Snowflake>, public val permissions: DiscordPermissions) {
    public val roles: Set<Snowflake> = roles.toSet()

    /** Whether this member holds all of [required]; an administrator holds everything. */
    public fun has(required: DiscordPermissions): Boolean {
        val administrator = permissions.bits and DiscordPermissions.ADMINISTRATOR.bits != 0L
        // ADMINISTRATORS_ONLY carries no bits: it is met by an administrator alone.
        return administrator || (required.bits != 0L && permissions.bits and required.bits == required.bits)
    }

    override fun toString(): String = "DiscordMember(${roles.size} roles)"
}

/** A slash command: [command], the [subcommands] path under it (`["group", "sub"]`), and the options given. */
@SculkExperimental
public class CommandInteraction(
    id: Snowflake,
    user: DiscordUser,
    guildId: Snowflake?,
    channelId: Snowflake?,
    locale: String?,
    responder: InteractionResponder,
    public val command: String,
    subcommands: List<String>,
    options: Map<String, OptionValue>,
    member: DiscordMember? = null,
) : Interaction(id, user, guildId, channelId, locale, responder, member) {
    public val subcommands: List<String> = subcommands.toList()
    public val options: Map<String, OptionValue> = options.toMap()

    /** The text given to option [name], or null when it was not given or is not text. */
    public fun text(name: String): String? = (options[name] as? OptionValue.Text)?.value

    /** The whole number given to option [name], or null when it was not given or is not one. */
    public fun integer(name: String): Long? = (options[name] as? OptionValue.Integer)?.value

    /** The decimal number given to option [name], or null when it was not given or is not one. */
    public fun number(name: String): Double? = (options[name] as? OptionValue.Number)?.value

    /** The choice given to option [name], or null when it was not given or is not a boolean. */
    public fun bool(name: String): Boolean? = (options[name] as? OptionValue.Bool)?.value

    /** The id given to a user, role, channel or mentionable option [name], or null when it was not given or is another kind. */
    public fun entity(name: String): Snowflake? = (options[name] as? OptionValue.Entity)?.id

    /** The file uploaded for option [name], or null when it was not given or is not a file. */
    public fun attachment(name: String): OptionValue.Attachment? = options[name] as? OptionValue.Attachment

    /** Answers by showing [modal]; its submission arrives at the handler for its custom id. */
    public suspend fun openModal(modal: Modal): SculkResult<Unit> = respondModal(modal)

    override fun toString(): String = "CommandInteraction(/${(listOf(command) + subcommands).joinToString(" ")} by ${user.id})"
}

/** A context-menu command on a user or a message, [target]. */
@SculkExperimental
public class ContextMenuInteraction(
    id: Snowflake,
    user: DiscordUser,
    guildId: Snowflake?,
    channelId: Snowflake?,
    locale: String?,
    responder: InteractionResponder,
    public val command: String,
    public val kind: ContextMenuCommand.Target,
    public val target: Snowflake,
    member: DiscordMember? = null,
) : Interaction(id, user, guildId, channelId, locale, responder, member) {
    /** Answers by showing [modal]; its submission arrives at the handler for its custom id. */
    public suspend fun openModal(modal: Modal): SculkResult<Unit> = respondModal(modal)
}

/** A value given to a command option. */
@SculkExperimental
public sealed class OptionValue {
    /** A string option's value. */
    @SculkExperimental
    public class Text(public val value: String) : OptionValue()

    /** An integer option's value. */
    @SculkExperimental
    public class Integer(public val value: Long) : OptionValue()

    /** A number option's value. */
    @SculkExperimental
    public class Number(public val value: Double) : OptionValue()

    /** A boolean option's value. */
    @SculkExperimental
    public class Bool(public val value: Boolean) : OptionValue()

    /** A user, role, channel or mentionable. */
    @SculkExperimental
    public class Entity(public val id: Snowflake) : OptionValue()

    /** An uploaded file, at [url] on Discord's CDN. */
    @SculkExperimental
    public class Attachment(public val id: Snowflake, public val fileName: String, public val url: String, public val size: Int) :
        OptionValue()
}

/** A press or selection on a component of [messageId], which carries [customId]. */
@SculkExperimental
public sealed class ComponentInteraction(
    id: Snowflake,
    user: DiscordUser,
    guildId: Snowflake?,
    channelId: Snowflake?,
    locale: String?,
    responder: InteractionResponder,
    public val customId: String,
    public val messageId: Snowflake,
    member: DiscordMember?,
) : Interaction(id, user, guildId, channelId, locale, responder, member) {
    /** Answers by replacing the message the component sits on. */
    public suspend fun update(message: DiscordMessage): SculkResult<Unit> = respondUpdate(message)

    /** Acknowledges without a visible answer; [editReply] then edits the component's message. */
    public suspend fun deferUpdate(): SculkResult<Unit> = respondDeferUpdate()

    /** Answers by showing [modal]; its submission arrives at the handler for its custom id. */
    public suspend fun openModal(modal: Modal): SculkResult<Unit> = respondModal(modal)
}

/** A press on a button of [messageId]. */
@SculkExperimental
public class ButtonInteraction(
    id: Snowflake,
    user: DiscordUser,
    guildId: Snowflake?,
    channelId: Snowflake?,
    locale: String?,
    responder: InteractionResponder,
    customId: String,
    messageId: Snowflake,
    member: DiscordMember? = null,
) : ComponentInteraction(id, user, guildId, channelId, locale, responder, customId, messageId, member) {
    override fun toString(): String = "ButtonInteraction($customId by ${user.id})"
}

/** A selection; [values] are option values for a string select, ids for an entity select. */
@SculkExperimental
public class SelectInteraction(
    id: Snowflake,
    user: DiscordUser,
    guildId: Snowflake?,
    channelId: Snowflake?,
    locale: String?,
    responder: InteractionResponder,
    customId: String,
    messageId: Snowflake,
    values: List<String>,
    member: DiscordMember? = null,
) : ComponentInteraction(id, user, guildId, channelId, locale, responder, customId, messageId, member) {
    public val values: List<String> = values.toList()

    override fun toString(): String = "SelectInteraction($customId by ${user.id})"
}

/** A submitted [Modal]: [values] by each input's custom id. */
@SculkExperimental
public class ModalSubmitInteraction(
    id: Snowflake,
    user: DiscordUser,
    guildId: Snowflake?,
    channelId: Snowflake?,
    locale: String?,
    responder: InteractionResponder,
    public val customId: String,
    values: Map<String, ModalValue>,
    /** The message whose component opened the modal, or null when a command did. */
    public val messageId: Snowflake?,
    member: DiscordMember? = null,
) : Interaction(id, user, guildId, channelId, locale, responder, member) {
    public val values: Map<String, ModalValue> = values.toMap()

    /** What was typed into text input [inputId], or null when the modal has no text input by that id. */
    public fun text(inputId: String): String? = (values[inputId] as? ModalValue.Text)?.value

    /** The option picked in radio group [inputId], or null when none was. */
    public fun choice(inputId: String): String? = (values[inputId] as? ModalValue.Radio)?.value

    /** The options picked in checkbox group or select [inputId]; empty when none. */
    public fun choices(inputId: String): List<String> = when (val value = values[inputId]) {
        is ModalValue.Selected -> value.values
        is ModalValue.Checkboxes -> value.values
        else -> emptyList()
    }

    /** Whether checkbox [inputId] was ticked. */
    public fun checked(inputId: String): Boolean = (values[inputId] as? ModalValue.Checked)?.value == true

    /** Replaces the message whose component opened the modal; fails when a command opened it. */
    public suspend fun update(message: DiscordMessage): SculkResult<Unit> = if (messageId ==
        null
    ) {
        DiscordFailure.InteractionExpired("a modal opened by a command has no message to update")
    } else {
        respondUpdate(message)
    }

    /** Acknowledges without a visible answer; [editReply] then edits the message whose component opened the modal. */
    public suspend fun deferUpdate(): SculkResult<Unit> = respondDeferUpdate()

    override fun toString(): String = "ModalSubmitInteraction($customId by ${user.id})"
}

/** What one modal input submitted. */
@SculkExperimental
public sealed class ModalValue {
    /** What a text input held. */
    @SculkExperimental
    public class Text(public val value: String) : ModalValue()

    /** The values chosen in a select menu, in the order Discord sent them. */
    @SculkExperimental
    public class Selected(values: List<String>) : ModalValue() {
        public val values: List<String> = values.toList()
    }

    /** The value of the chosen radio button, or null when none was. */
    @SculkExperimental
    public class Radio(public val value: String?) : ModalValue()

    /** The values of the ticked boxes of a checkbox group. */
    @SculkExperimental
    public class Checkboxes(values: List<String>) : ModalValue() {
        public val values: List<String> = values.toList()
    }

    /** Whether a single checkbox was ticked. */
    @SculkExperimental
    public class Checked(public val value: Boolean) : ModalValue()
}

private val DENIED = ClassicMessage("You do not have permission to do that.")
