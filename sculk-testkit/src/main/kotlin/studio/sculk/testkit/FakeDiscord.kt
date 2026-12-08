package studio.sculk.testkit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.discord.ActionRow
import studio.sculk.discord.ButtonInteraction
import studio.sculk.discord.ChannelInfo
import studio.sculk.discord.ClassicMessage
import studio.sculk.discord.CommandInteraction
import studio.sculk.discord.CommandSet
import studio.sculk.discord.ComponentsMessage
import studio.sculk.discord.Container
import studio.sculk.discord.ContainerChild
import studio.sculk.discord.DiscordBackend
import studio.sculk.discord.DiscordConnection
import studio.sculk.discord.DiscordFailure
import studio.sculk.discord.DiscordMember
import studio.sculk.discord.DiscordMessage
import studio.sculk.discord.DiscordUser
import studio.sculk.discord.InteractionResponder
import studio.sculk.discord.InteractionSink
import studio.sculk.discord.InteractiveButton
import studio.sculk.discord.Modal
import studio.sculk.discord.ModalSubmitInteraction
import studio.sculk.discord.ModalValue
import studio.sculk.discord.OptionValue
import studio.sculk.discord.Section
import studio.sculk.discord.SelectInteraction
import studio.sculk.discord.SelectMenu
import studio.sculk.discord.SentMessage
import studio.sculk.discord.SlashCommand
import studio.sculk.discord.Snowflake
import studio.sculk.testing.Faults
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A [DiscordBackend] with no gateway: it records what the bot sends and registers, and plays
 * users pressing buttons, choosing options, running commands and submitting modals, each answered
 * through the same `Interaction` API as on Discord.
 *
 * It refuses what no real user could do or what it cannot model: running a command that was never
 * registered, pressing a button or using a select that no message delivered through it carries,
 * submitting a modal the bot never opened, and acting before the bot connects. Channels exist only
 * once added with [addChannel]; one added as hidden behaves as an obfuscated channel does. It does
 * not model the 3-second and 15-minute answer deadlines or rate limits. An interaction carries the
 * [DiscordMember] given to it, or none, as in a DM.
 *
 * ```kotlin
 * val discord = FakeDiscord()
 * val bot = DiscordBot.open(scope, discord).getOrThrow()
 * discord.addChannel(channel, "staff")
 * val press = discord.pressButton("confirm:abc")
 * val answer = press.awaitAnswer()
 * ```
 */
@SculkExperimental
public class FakeDiscord(public val selfId: Snowflake = Snowflake(SELF)) : DiscordBackend {
    override val name: String get() = "Fake"

    private val ids = AtomicLong(FIRST_ID)
    private val channels = java.util.concurrent.ConcurrentHashMap<Snowflake, ChannelInfo>()
    private val delivered = CopyOnWriteArrayList<DiscordMessage>()
    private val openModals = CopyOnWriteArrayList<Modal>()
    private val messageLog = CopyOnWriteArrayList<FakeSentMessage>()
    private val commandSets = java.util.concurrent.ConcurrentHashMap<Snowflake, CommandSet>()

    @Volatile
    private var sink: InteractionSink? = null

    /**
     * Faults to inject into what the bot asks of Discord. Operations are named `send`, `edit`,
     * `register commands`, `channel`, and for answers to an interaction `reply`, `defer`, `update`,
     * `defer update`, `open modal`, `follow up` and `edit reply`. [Faults.Kind.FAIL] returns the failure
     * given, such as a `DiscordFailure.Rejected`; [Faults.Kind.TIME_OUT] returns the
     * [SculkFailure.Timeout] of a request Discord never answered. Either leaves nothing sent or
     * recorded. Discord answers every request it receives, so the fake refuses [Faults.Kind.DROP].
     */
    public val faults: Faults = Faults(
        "FakeDiscord",
        mapOf(Faults.Kind.DROP to "Discord answers every request it receives; fail it or time it out instead"),
    )

    private fun injected(operation: String): SculkFailure? {
        val fault = faults.take(operation, INJECTABLE) ?: return null
        return fault.failure ?: SculkFailure.Timeout("Discord's answer to '$operation'", REQUEST_TIMEOUT)
    }

    /** Whether a bot is connected. */
    public val isConnected: Boolean get() = sink != null

    /** Every message sent or edited through the bot, in order. */
    public val sent: List<FakeSentMessage> get() = messageLog.toList()

    /** The commands registered globally, or null when none were. */
    public val globalCommands: CommandSet? get() = commandSets[GLOBAL]

    /** The commands registered in guild [guildId], or null. */
    public fun guildCommands(guildId: Snowflake): CommandSet? = commandSets[guildId]

    /** Adds a channel the bot can send to, or, when [hidden], one it cannot view, as Discord obfuscates it. */
    public fun addChannel(id: Snowflake, name: String, hidden: Boolean = false, guildId: Snowflake? = null) {
        channels[id] = ChannelInfo(id, if (hidden) null else name, hidden, guildId)
    }

    override suspend fun connect(sink: InteractionSink): SculkResult<DiscordConnection> {
        check(this.sink == null) { "This fake already has a connected bot; use one fake per bot." }
        this.sink = sink
        return SculkResult.success(Connection())
    }

    /** A user running slash command [command] with [options], below [subcommands]. */
    public fun runCommand(
        command: String,
        options: Map<String, OptionValue> = emptyMap(),
        subcommands: List<String> = emptyList(),
        user: DiscordUser = USER,
        channelId: Snowflake? = null,
        guildId: Snowflake? = null,
        member: DiscordMember? = null,
    ): FakeInteraction {
        val registered = commandSets.values.flatMap { it.commands }.filterIsInstance<SlashCommand>().any { it.name == command }
        require(registered) { "No slash command '/$command' is registered; register it before a user can run it." }
        val responder = Responder()
        deliver(CommandInteraction(next(), user, guildId, channelId, LOCALE, responder, command, subcommands, options, member))
        return responder.handle
    }

    /** A user pressing the button with [customId] on message [messageId]. */
    public fun pressButton(
        customId: String,
        messageId: Snowflake = lastMessageId(),
        user: DiscordUser = USER,
        channelId: Snowflake? = null,
        member: DiscordMember? = null,
    ): FakeInteraction {
        require(customId in deliveredButtons()) { "No message delivered through this fake has a button '$customId'." }
        val responder = Responder()
        deliver(ButtonInteraction(next(), user, null, channelId, LOCALE, responder, customId, messageId, member))
        return responder.handle
    }

    /** A user choosing [values] in the select with [customId]. */
    public fun select(
        customId: String,
        values: List<String>,
        messageId: Snowflake = lastMessageId(),
        user: DiscordUser = USER,
        member: DiscordMember? = null,
    ): FakeInteraction {
        require(customId in deliveredSelects()) { "No message delivered through this fake has a select '$customId'." }
        val responder = Responder()
        deliver(SelectInteraction(next(), user, null, null, LOCALE, responder, customId, messageId, values, member))
        return responder.handle
    }

    /** A user submitting the open modal [customId] with [values] by input id. */
    public fun submitModal(
        customId: String,
        values: Map<String, ModalValue>,
        messageId: Snowflake? = null,
        user: DiscordUser = USER,
        member: DiscordMember? = null,
    ): FakeInteraction {
        val modal = openModals.lastOrNull { it.customId == customId }
        require(modal != null) { "The bot never opened a modal '$customId'." }
        val responder = Responder()
        deliver(ModalSubmitInteraction(next(), user, null, null, LOCALE, responder, customId, values, messageId, member))
        return responder.handle
    }

    private fun deliver(interaction: studio.sculk.discord.Interaction) {
        val target = checkNotNull(sink) { "No bot is connected to this fake." }
        target.accept(interaction)
    }

    private fun next(): Snowflake = Snowflake(ids.getAndIncrement())

    private fun lastMessageId(): Snowflake = messageLog.lastOrNull()?.id ?: Snowflake(0)

    private fun deliveredButtons(): Set<String> =
        delivered.flatMap(::rowItems).filterIsInstance<InteractiveButton>().mapTo(HashSet()) { it.customId } +
            delivered.flatMap(::sectionButtons)

    private fun deliveredSelects(): Set<String> =
        delivered.flatMap(::rowItems).filterIsInstance<SelectMenu>().mapTo(HashSet()) { it.customId }

    private fun children(message: DiscordMessage): List<ContainerChild> = when (message) {
        is ComponentsMessage -> message.components.flatMap {
            when (it) {
                is Container -> it.children
                is ContainerChild -> listOf(it)
            }
        }

        is ClassicMessage -> message.rows
    }

    private fun rowItems(message: DiscordMessage) = children(message).filterIsInstance<ActionRow>().flatMap { it.items }

    private fun sectionButtons(message: DiscordMessage) =
        children(message).filterIsInstance<Section>().mapNotNull { (it.accessory as? InteractiveButton)?.customId }

    private inner class Connection : DiscordConnection {
        override val selfId: Snowflake get() = this@FakeDiscord.selfId

        override suspend fun send(channelId: Snowflake, message: DiscordMessage): SculkResult<SentMessage> {
            injected("send")?.let { return it }
            val channel = channels[channelId]
            if (channel == null || channel.hidden) return DiscordFailure.NoSuchChannel(channelId)
            val id = next()
            delivered += message
            messageLog += FakeSentMessage(id, channelId, message, edited = false)
            return SculkResult.success(SentMessage(id, channelId))
        }

        override suspend fun edit(channelId: Snowflake, messageId: Snowflake, message: DiscordMessage): SculkResult<SentMessage> {
            injected("edit")?.let { return it }
            if (messageLog.none { it.id == messageId && it.channelId == channelId }) {
                return DiscordFailure.Rejected(404, UNKNOWN_MESSAGE, "Unknown Message")
            }
            delivered += message
            messageLog += FakeSentMessage(messageId, channelId, message, edited = true)
            return SculkResult.success(SentMessage(messageId, channelId))
        }

        override suspend fun registerCommands(commands: CommandSet, guildId: Snowflake?): SculkResult<Unit> {
            injected("register commands")?.let { return it }
            commandSets[guildId ?: GLOBAL] = commands
            return SculkResult.ok()
        }

        override suspend fun channel(id: Snowflake): SculkResult<ChannelInfo> = injected("channel")
            ?: channels[id]?.let { SculkResult.success(it) }
            ?: DiscordFailure.NoSuchChannel(id)

        override fun close() {
            sink = null
        }
    }

    private inner class Responder : InteractionResponder {
        val handle = FakeInteraction()

        private fun record(answer: FakeAnswer): SculkResult<Unit> {
            handle.record(answer)
            return SculkResult.ok()
        }

        override suspend fun reply(message: DiscordMessage, ephemeral: Boolean): SculkResult<Unit> {
            injected("reply")?.let { return it }
            delivered += message
            return record(FakeAnswer.Reply(message, ephemeral))
        }

        override suspend fun defer(ephemeral: Boolean): SculkResult<Unit> = injected("defer") ?: record(FakeAnswer.Deferred(ephemeral))

        override suspend fun update(message: DiscordMessage): SculkResult<Unit> {
            injected("update")?.let { return it }
            delivered += message
            return record(FakeAnswer.Updated(message))
        }

        override suspend fun deferUpdate(): SculkResult<Unit> = injected("defer update") ?: record(FakeAnswer.DeferredUpdate)

        override suspend fun openModal(modal: Modal): SculkResult<Unit> {
            injected("open modal")?.let { return it }
            openModals += modal
            return record(FakeAnswer.ModalOpened(modal))
        }

        override suspend fun followUp(message: DiscordMessage, ephemeral: Boolean): SculkResult<SentMessage> {
            injected("follow up")?.let { return it }
            delivered += message
            record(FakeAnswer.FollowUp(message, ephemeral))
            return SculkResult.success(SentMessage(next(), Snowflake(0)))
        }

        override suspend fun editReply(message: DiscordMessage): SculkResult<Unit> {
            injected("edit reply")?.let { return it }
            delivered += message
            return record(FakeAnswer.EditedReply(message))
        }
    }

    @SculkExperimental
    public companion object {
        /** The user every simulated interaction comes from unless told otherwise. */
        public val USER: DiscordUser = DiscordUser(Snowflake(1000), "tester", "Tester")
        private const val SELF = 999L
        private const val FIRST_ID = 1_000_000L
        private const val LOCALE = "en-US"
        private const val UNKNOWN_MESSAGE = 10008
        private val INJECTABLE = setOf(Faults.Kind.FAIL, Faults.Kind.TIME_OUT)

        // The limit an injected timeout reports; the fake returns at once rather than wait it.
        private val REQUEST_TIMEOUT = 10.seconds
        private val GLOBAL = Snowflake(0)
    }
}

/** A message the fake recorded; an edit is recorded again under the same [id]. */
@SculkExperimental
public class FakeSentMessage(
    public val id: Snowflake,
    public val channelId: Snowflake,
    public val message: DiscordMessage,
    public val edited: Boolean,
) {
    override fun toString(): String = "FakeSentMessage($id in $channelId${if (edited) ", edited" else ""})"
}

/** How the bot answered one simulated interaction, in order. */
@SculkExperimental
public class FakeInteraction internal constructor() {
    private val log = CopyOnWriteArrayList<FakeAnswer>()
    private val first = CompletableDeferred<FakeAnswer>()

    public val answers: List<FakeAnswer> get() = log.toList()

    internal fun record(answer: FakeAnswer) {
        log += answer
        first.complete(answer)
    }

    /** Waits up to [timeout] of real time for the first answer, which a handler gives on an I/O thread. */
    public suspend fun awaitAnswer(timeout: Duration = 5.seconds): FakeAnswer =
        withContext(Dispatchers.IO) { withTimeout(timeout) { first.await() } }
}

/** One answer to an interaction. */
@SculkExperimental
public sealed class FakeAnswer {
    /** `reply`, with its message. */
    @SculkExperimental
    public class Reply(public val message: DiscordMessage, public val ephemeral: Boolean) : FakeAnswer()

    /** `defer`. */
    @SculkExperimental
    public class Deferred(public val ephemeral: Boolean) : FakeAnswer()

    /** `update`, with the replacement message. */
    @SculkExperimental
    public class Updated(public val message: DiscordMessage) : FakeAnswer()

    /** `deferUpdate`. */
    @SculkExperimental
    public data object DeferredUpdate : FakeAnswer()

    /** `openModal`, with the modal shown. */
    @SculkExperimental
    public class ModalOpened(public val modal: Modal) : FakeAnswer()

    /** `followUp`, with its message. */
    @SculkExperimental
    public class FollowUp(public val message: DiscordMessage, public val ephemeral: Boolean) : FakeAnswer()

    /** `editReply`, with the replacement message. */
    @SculkExperimental
    public class EditedReply(public val message: DiscordMessage) : FakeAnswer()
}
