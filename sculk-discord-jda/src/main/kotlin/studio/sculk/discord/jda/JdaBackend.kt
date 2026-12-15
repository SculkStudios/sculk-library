package studio.sculk.discord.jda

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.JDABuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.Component
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.events.GenericEvent
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.MessageContextInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.UserContextInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.EntitySelectInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InvalidTokenException
import net.dv8tion.jda.api.hooks.EventListener
import net.dv8tion.jda.api.interactions.Interaction
import net.dv8tion.jda.api.interactions.callbacks.IMessageEditCallback
import net.dv8tion.jda.api.interactions.callbacks.IModalCallback
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.requests.RestAction
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.discord.ButtonInteraction
import studio.sculk.discord.ChannelInfo
import studio.sculk.discord.CommandInteraction
import studio.sculk.discord.CommandSet
import studio.sculk.discord.ContextMenuCommand
import studio.sculk.discord.ContextMenuInteraction
import studio.sculk.discord.DiscordBackend
import studio.sculk.discord.DiscordConnection
import studio.sculk.discord.DiscordFailure
import studio.sculk.discord.DiscordMember
import studio.sculk.discord.DiscordMessage
import studio.sculk.discord.DiscordPermissions
import studio.sculk.discord.DiscordUser
import studio.sculk.discord.InteractionResponder
import studio.sculk.discord.InteractionSink
import studio.sculk.discord.Modal
import studio.sculk.discord.ModalSubmitInteraction
import studio.sculk.discord.ModalValue
import studio.sculk.discord.OptionValue
import studio.sculk.discord.SelectInteraction
import studio.sculk.discord.SentMessage
import studio.sculk.discord.Snowflake
import studio.sculk.map
import java.time.Duration
import java.util.EnumSet
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration as KotlinDuration

/**
 * Discord through JDA 6.7. The bot logs in on [studio.sculk.discord.DiscordBot.open] and out when
 * its scope closes. JDA is not bundled; load `net.dv8tion:JDA` through Paper's `libraries`.
 *
 * [intents] default to none beyond the `GUILDS` intent JDA always opens, which finds channels by id and needs no approval: slash
 * commands, buttons, selects and modals arrive without any intent. Add privileged intents only for
 * what the plugin reads. [configure] runs last on the builder, for anything else JDA offers.
 * Logging in waits at most [connectTimeout] for JDA to be ready; past it the client shuts down and
 * the start fails with [DiscordFailure.Unreachable], so an unreachable Discord cannot hold a plugin's
 * enable.
 *
 * Channels the bot cannot view are obfuscated by Discord (`CHANNEL_OBFUSCATED`): their names are
 * never shown, and [studio.sculk.discord.ChannelInfo.hidden] reports them.
 */
@SculkExperimental
public class JdaBackend(
    private val token: Secret,
    intents: Set<GatewayIntent> = emptySet(),
    private val connectTimeout: KotlinDuration = 30.seconds,
    private val configure: (JDABuilder) -> Unit = {},
) : DiscordBackend {
    private val intents: Set<GatewayIntent> = intents.toSet()

    init {
        require(connectTimeout.isPositive() && connectTimeout.isFinite()) { "connectTimeout is positive and finite, not $connectTimeout." }
    }

    override val name: String get() = "JDA"

    override suspend fun connect(sink: InteractionSink): SculkResult<DiscordConnection> {
        val secret = token.reveal().trim()
        // Security boundary: JDA quotes a token with a blank in it in its error, which would end up in the log.
        if (secret.any(Char::isWhitespace)) return DiscordFailure.Rejected(401, null, "the bot token holds a space or line break")
        val builder = JDABuilder.createLight(
            secret,
            if (intents.isEmpty()) EnumSet.noneOf(GatewayIntent::class.java) else EnumSet.copyOf(intents),
        )
            .addEventListeners(Listener(sink))
        configure(builder)
        val jda = try {
            builder.build()
        } catch (_: InvalidTokenException) {
            return DiscordFailure.Rejected(401, null, "the bot token is not valid")
        } catch (error: IllegalArgumentException) {
            return DiscordFailure.Rejected(400, null, withoutToken(error.message ?: "JDA refused its configuration", secret))
        }
        try {
            // awaitReady waits forever but honours interrupts, which runInterruptible delivers at the timeout.
            val ready = withTimeoutOrNull(connectTimeout) { runInterruptible(Dispatchers.IO) { jda.awaitReady() } }
            if (ready == null) {
                jda.shutdownNow()
                return DiscordFailure.Unreachable("JDA was not ready within $connectTimeout")
            }
        } catch (error: IllegalStateException) {
            jda.shutdownNow()
            return DiscordFailure.Unreachable(withoutToken(error.message ?: "JDA could not log in", secret))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            jda.shutdownNow()
            throw cancelled
        }
        return SculkResult.success(JdaConnection(jda))
    }

    private fun withoutToken(message: String, secret: String): String =
        if (secret.isEmpty()) message else message.replace(secret, "<token>")

    override fun toString(): String = "JdaBackend(intents=$intents)"
}

private class JdaConnection(private val jda: JDA) : DiscordConnection {
    override val selfId: Snowflake = Snowflake(jda.selfUser.idLong)

    override suspend fun send(channelId: Snowflake, message: DiscordMessage): SculkResult<SentMessage> {
        val channel = jda.getChannelById(MessageChannel::class.java, channelId.raw) ?: return DiscordFailure.NoSuchChannel(channelId)
        return rest { channel.sendMessage(JdaMapping.create(message)) }.map { SentMessage(Snowflake(it.idLong), channelId) }
    }

    override suspend fun edit(channelId: Snowflake, messageId: Snowflake, message: DiscordMessage): SculkResult<SentMessage> {
        val channel = jda.getChannelById(MessageChannel::class.java, channelId.raw) ?: return DiscordFailure.NoSuchChannel(channelId)
        return rest { channel.editMessageById(messageId.raw, JdaMapping.edit(message)) }.map { SentMessage(messageId, channelId) }
    }

    override suspend fun registerCommands(commands: CommandSet, guildId: Snowflake?): SculkResult<Unit> {
        val update = if (guildId == null) {
            jda.updateCommands()
        } else {
            val guild = jda.getGuildById(guildId.raw) ?: return DiscordFailure.Rejected(404, null, "the bot is not in guild $guildId")
            guild.updateCommands()
        }
        return rest { update.addCommands(commands.commands.map(JdaMapping::command)) }.map { }
    }

    override suspend fun channel(id: Snowflake): SculkResult<ChannelInfo> {
        val channel = jda.getGuildChannelById(id.raw) ?: return DiscordFailure.NoSuchChannel(id)
        val hidden = channel.isObfuscated
        return SculkResult.success(ChannelInfo(id, if (hidden) null else channel.name, hidden, Snowflake(channel.guild.idLong)))
    }

    override fun close() {
        jda.shutdown()
        if (!jda.awaitShutdown(SHUTDOWN)) jda.shutdownNow()
    }

    private companion object {
        val SHUTDOWN: Duration = Duration.ofSeconds(5)
    }
}

/** Runs a JDA request and turns Discord's refusal into [DiscordFailure.Rejected]. */
internal suspend fun <T> rest(action: () -> RestAction<T>): SculkResult<T> = try {
    SculkResult.success(action().submit().await())
} catch (error: CompletionException) {
    failure(error.cause ?: error)
} catch (error: ErrorResponseException) {
    failure(error)
} catch (error: CancellationException) {
    throw error
} catch (error: IllegalStateException) {
    DiscordFailure.Unreachable(error.message ?: "JDA refused the request", error)
}

private fun failure(error: Throwable): SculkFailure = when (error) {
    is ErrorResponseException -> DiscordFailure.Rejected(error.response.code, error.errorCode, error.meaning)
    else -> DiscordFailure.Unreachable(error.message ?: error::class.simpleName.orEmpty(), error)
}

private class Listener(private val sink: InteractionSink) : EventListener {
    override fun onEvent(event: GenericEvent) {
        val interaction = when (event) {
            is SlashCommandInteractionEvent -> command(event)

            is UserContextInteractionEvent ->
                ContextMenuInteraction(
                    id(
                        event,
                    ),
                    user(
                        event.user,
                    ),
                    guild(
                        event,
                    ),
                    channel(
                        event,
                    ),
                    locale(event), Responder(event), event.name, ContextMenuCommand.Target.USER, Snowflake(event.target.idLong),
                    member(event),
                )

            is MessageContextInteractionEvent ->
                ContextMenuInteraction(
                    id(
                        event,
                    ),
                    user(
                        event.user,
                    ),
                    guild(
                        event,
                    ),
                    channel(
                        event,
                    ),
                    locale(event), Responder(event), event.name, ContextMenuCommand.Target.MESSAGE, Snowflake(event.target.idLong),
                    member(event),
                )

            is ButtonInteractionEvent ->
                ButtonInteraction(
                    id(event),
                    user(event.user),
                    guild(event),
                    channel(event),
                    locale(event),
                    Responder(event),
                    event.componentId,
                    Snowflake(event.messageIdLong),
                    member(event),
                )

            is StringSelectInteractionEvent ->
                SelectInteraction(
                    id(
                        event,
                    ),
                    user(
                        event.user,
                    ),
                    guild(
                        event,
                    ),
                    channel(event), locale(event), Responder(event), event.componentId, Snowflake(event.messageIdLong), event.values,
                    member(event),
                )

            is EntitySelectInteractionEvent ->
                SelectInteraction(
                    id(
                        event,
                    ),
                    user(
                        event.user,
                    ),
                    guild(event), channel(event), locale(event), Responder(event), event.componentId, Snowflake(event.messageIdLong),
                    event.values.map {
                        it.id
                    },
                    member(event),
                )

            is ModalInteractionEvent -> modal(event)

            else -> null
        }
        interaction?.let(sink::accept)
    }

    private fun command(event: SlashCommandInteractionEvent): CommandInteraction {
        val path = listOfNotNull(event.subcommandGroup, event.subcommandName)
        val options = event.options.associate { it.name to option(it) }
        return CommandInteraction(
            id(
                event,
            ),
            user(event.user), guild(event), channel(event), locale(event), Responder(event), event.name, path, options, member(event),
        )
    }

    private fun option(mapping: OptionMapping): OptionValue = when (mapping.type) {
        OptionType.INTEGER -> OptionValue.Integer(mapping.asLong)
        OptionType.NUMBER -> OptionValue.Number(mapping.asDouble)
        OptionType.BOOLEAN -> OptionValue.Bool(mapping.asBoolean)
        OptionType.USER, OptionType.ROLE, OptionType.CHANNEL, OptionType.MENTIONABLE -> OptionValue.Entity(Snowflake(mapping.asLong))
        OptionType.ATTACHMENT -> mapping.asAttachment.let { OptionValue.Attachment(Snowflake(it.idLong), it.fileName, it.url, it.size) }
        else -> OptionValue.Text(mapping.asString)
    }

    private fun modal(event: ModalInteractionEvent): ModalSubmitInteraction {
        val values = event.values.associate { mapping ->
            mapping.customId to when (mapping.type) {
                Component.Type.TEXT_INPUT -> ModalValue.Text(mapping.asString)
                Component.Type.RADIO_GROUP -> ModalValue.Radio(mapping.asOptionalString)
                Component.Type.CHECKBOX_GROUP -> ModalValue.Checkboxes(mapping.asStringList)
                Component.Type.CHECKBOX -> ModalValue.Checked(mapping.asBoolean)
                else -> ModalValue.Selected(mapping.asStringList)
            }
        }
        return ModalSubmitInteraction(
            id(event), user(event.user), guild(event), channel(event), locale(event), Responder(event), event.modalId, values,
            event.message?.idLong?.let(::Snowflake),
            member(event),
        )
    }

    private fun id(event: Interaction) = Snowflake(event.idLong)

    private fun guild(event: Interaction) = event.guild?.idLong?.let(::Snowflake)

    // Interaction payloads are not obfuscated, so the id is real even where the bot cannot see the channel.
    private fun channel(event: Interaction) = event.channelIdLong.takeIf { it != 0L }?.let(::Snowflake)

    private fun locale(event: Interaction) = event.userLocale.locale

    private fun user(user: User) = DiscordUser(Snowflake(user.idLong), user.name, user.globalName, user.isBot)

    // The permissions JDA computes in the interaction's channel, overwrites included; Discord sends none outside a guild.
    private fun member(event: Interaction): DiscordMember? {
        val member = event.member ?: return null
        val channel = event.channel as? GuildChannel
        val permissions = if (channel != null) member.getPermissions(channel) else member.permissions
        return DiscordMember(member.roles.mapTo(HashSet()) { Snowflake(it.idLong) }, DiscordPermissions(Permission.getRaw(permissions)))
    }
}

private class Responder(private val event: IReplyCallback) : InteractionResponder {
    override suspend fun reply(message: DiscordMessage, ephemeral: Boolean): SculkResult<Unit> =
        rest { event.reply(JdaMapping.create(message)).setEphemeral(ephemeral) }.map { }

    override suspend fun defer(ephemeral: Boolean): SculkResult<Unit> = rest { event.deferReply(ephemeral) }.map { }

    override suspend fun update(message: DiscordMessage): SculkResult<Unit> {
        val callback = event as? IMessageEditCallback ?: return unsupported("update a message")
        return rest { callback.editMessage(JdaMapping.edit(message)) }.map { }
    }

    override suspend fun deferUpdate(): SculkResult<Unit> {
        val callback = event as? IMessageEditCallback ?: return unsupported("defer an update")
        return rest { callback.deferEdit() }.map { }
    }

    override suspend fun openModal(modal: Modal): SculkResult<Unit> {
        val callback = event as? IModalCallback ?: return unsupported("open a modal")
        return rest { callback.replyModal(JdaMapping.modal(modal)) }.map { }
    }

    override suspend fun followUp(message: DiscordMessage, ephemeral: Boolean): SculkResult<SentMessage> =
        rest { event.hook.sendMessage(JdaMapping.create(message)).setEphemeral(ephemeral) }
            .map { SentMessage(Snowflake(it.idLong), Snowflake(it.channelIdLong)) }

    override suspend fun editReply(message: DiscordMessage): SculkResult<Unit> = rest {
        event.hook.editOriginal(JdaMapping.edit(message))
    }.map { }

    private fun unsupported(what: String): SculkFailure = DiscordFailure.InteractionExpired("this kind of interaction cannot $what")
}
