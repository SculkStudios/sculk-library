package studio.sculk.discord

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.flatMap
import studio.sculk.getOrElse
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * A gateway connection's operations, implemented by a backend such as `sculk-discord-jda`. Sculk
 * validates every message and command set before calling, so a backend only translates.
 */
@SculkExperimental
public interface DiscordConnection : SculkHandle {
    /** The bot's own user id. */
    public val selfId: Snowflake

    /**
     * Sends [message] to channel [channelId]. Fails with [DiscordFailure.NoSuchChannel] when the bot
     * cannot see it, or with what Discord answered; the backend waits out rate limits itself.
     */
    public suspend fun send(channelId: Snowflake, message: DiscordMessage): SculkResult<SentMessage>

    /** Replaces message [messageId] in channel [channelId] with [message]; fails as [send] does, or when the message is gone. */
    public suspend fun edit(channelId: Snowflake, messageId: Snowflake, message: DiscordMessage): SculkResult<SentMessage>

    /** Replaces every command registered globally, or in guild [guildId], with [commands]. */
    public suspend fun registerCommands(commands: CommandSet, guildId: Snowflake?): SculkResult<Unit>

    /** What Discord reports about channel [id]; [DiscordFailure.NoSuchChannel] when the bot cannot see it. */
    public suspend fun channel(id: Snowflake): SculkResult<ChannelInfo>
}

/**
 * A Discord library under a [DiscordBot]: it owns the gateway, logs in when [connect] is called
 * and hands every interaction to the sink, from whatever thread it receives them on, without
 * blocking. Closing the connection logs out and returns once the gateway is closed.
 */
@SculkExperimental
public interface DiscordBackend {
    /** A name for messages, such as `JDA`. */
    public val name: String

    /**
     * Logs in and suspends until the gateway is ready, then hands every interaction to [sink]. A token
     * Discord refuses fails with [DiscordFailure.Rejected]; no answer in time fails with
     * [DiscordFailure.Unreachable]. Whoever called this closes the connection.
     */
    public suspend fun connect(sink: InteractionSink): SculkResult<DiscordConnection>
}

/** Receives interactions from a backend. Never blocks. */
@SculkExperimental
public fun interface InteractionSink {
    /** Takes [interaction] from the backend; called on the backend's thread and returns at once. */
    public fun accept(interaction: Interaction)
}

/**
 * A channel as the bot sees it. A channel the bot cannot view arrives with
 * its name replaced and flagged `CHANNEL_OBFUSCATED`: [hidden] is then true and [name] null.
 */
@SculkExperimental
public class ChannelInfo(public val id: Snowflake, public val name: String?, public val hidden: Boolean, public val guildId: Snowflake?) {
    override fun toString(): String = "ChannelInfo($id, ${if (hidden) "hidden" else name})"
}

/**
 * A Discord bot: sending, commands, and interaction handlers and collectors, over a
 * [DiscordBackend]. It belongs to the scope it was opened in and logs out when that scope closes.
 *
 * Handlers run on an I/O thread, never a game thread, with the scope's execution in their context,
 * so `withGlobal`, `withRegion` and `withEntity` reach the world. A handler that throws is reported
 * to the bot's `onFailure` as [SculkFailure.OperationFailed], by default the plugin log, and the user
 * sees Discord's "interaction failed". An interaction nobody handles is left unanswered. A call that
 * returns a result after the bot closed fails with [SculkFailure.Closed].
 *
 * Handlers run for whoever used the command or component: check `Interaction.requirePermissions`
 * or `requireRoles` before a handler acts for staff.
 *
 * Every member may be called from any thread.
 */
@SculkExperimental
public interface DiscordBot : SculkHandle {
    public val selfId: Snowflake
    public val isClosed: Boolean

    /** Sends [message] to channel [channelId], after validating it. */
    public suspend fun send(channelId: Snowflake, message: DiscordMessage): SculkResult<SentMessage>

    /** Replaces message [messageId] in channel [channelId] with [message], after validating it. */
    public suspend fun edit(channelId: Snowflake, messageId: Snowflake, message: DiscordMessage): SculkResult<SentMessage>

    /** Replaces the bot's commands globally, or in [guildId] (instant, for testing), after validating them together. */
    public suspend fun registerCommands(commands: List<DiscordCommandSpec>, guildId: Snowflake? = null): SculkResult<Unit>

    /** Channel [id] as the bot sees it; its name is null when Discord hides it from the bot. */
    public suspend fun channel(id: Snowflake): SculkResult<ChannelInfo>

    /** Runs [handler] for slash command [name]. A second handler for one name throws [IllegalStateException]. */
    public fun onCommand(name: String, handler: suspend (CommandInteraction) -> Unit): SculkHandle

    /** Runs [handler] for the user or message command [name]. A second handler for one name throws [IllegalStateException]. */
    public fun onContextMenu(name: String, handler: suspend (ContextMenuInteraction) -> Unit): SculkHandle

    /**
     * Runs [handler] for buttons whose custom id is [prefix] or starts with `prefix:`. The longest
     * matching prefix wins, so `shop:buy` overrides `shop`.
     */
    public fun onButton(prefix: String, handler: suspend (ButtonInteraction) -> Unit): SculkHandle

    /** Runs [handler] for select menus whose custom id is [prefix] or starts with `prefix:`, as [onButton] matches buttons. */
    public fun onSelect(prefix: String, handler: suspend (SelectInteraction) -> Unit): SculkHandle

    /** Runs [handler] for modals whose custom id is [prefix] or starts with `prefix:`, as [onButton] matches buttons. */
    public fun onModal(prefix: String, handler: suspend (ModalSubmitInteraction) -> Unit): SculkHandle

    /**
     * Suspends until a button with exactly [customId] is pressed by someone [filter] accepts, and
     * returns that press unanswered, or [SculkFailure.Timeout] after [timeout]. While it waits, the
     * press goes to this collector and to no handler; presses [filter] refuses go to handlers as
     * usual. The wait ends with its caller: cancelling the coroutine unregisters it. Use
     * [InteractionIds.unique] so two waits never share an id.
     *
     * Anyone who can see the message can press its buttons, so [filter] has no default: name who
     * may answer, such as `{ it.user.id == asker }` or `{ it.hasPermissions(DiscordPermissions.BAN_MEMBERS) }`.
     */
    public suspend fun awaitButton(
        customId: String,
        timeout: Duration,
        filter: (ButtonInteraction) -> Boolean,
    ): SculkResult<ButtonInteraction>

    /** As [awaitButton], for the submission of modal [customId]. */
    public suspend fun awaitModal(
        customId: String,
        timeout: Duration,
        filter: (ModalSubmitInteraction) -> Boolean,
    ): SculkResult<ModalSubmitInteraction>

    @SculkExperimental
    public companion object {
        /** How many handlers run at once by default. */
        public const val DEFAULT_MAX_CONCURRENT_HANDLERS: Int = 64

        /**
         * Connects [backend] and returns the bot, owned by [scope]: it logs out when the scope closes at the latest,
         * or earlier with [close]. A closed [scope] is a bug and
         * throws [IllegalStateException].
         *
         * At most [maxConcurrentHandlers] handlers run at once, since every interaction is a user's
         * click and handlers usually reach a database. An interaction arriving while all are busy is
         * answered with [busy], visible only to its user, and runs no handler.
         */
        public suspend fun open(
            scope: SculkScope,
            backend: DiscordBackend,
            maxConcurrentHandlers: Int = DEFAULT_MAX_CONCURRENT_HANDLERS,
            busy: DiscordMessage = BUSY,
            onFailure: FailureReporter = scope.failures,
        ): SculkResult<DiscordBot> {
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; a bot opened in it would never log out." }
            require(maxConcurrentHandlers >= 1) { "maxConcurrentHandlers is at least 1, not $maxConcurrentHandlers." }
            val bot = RunningBot(scope, backend.name, maxConcurrentHandlers, busy, onFailure)
            return when (val connected = backend.connect(bot::dispatch)) {
                is SculkFailure -> connected

                is SculkResult.Success -> {
                    bot.attach(connected.value)
                    scope.resources.own(bot)
                    SculkResult.success(bot)
                }
            }
        }

        /** [open] for Java: runs in [scope] and completes the future with the bot or why it could not connect. */
        @JvmStatic
        @JvmOverloads
        public fun openAsync(
            scope: SculkScope,
            backend: DiscordBackend,
            maxConcurrentHandlers: Int = DEFAULT_MAX_CONCURRENT_HANDLERS,
            busy: DiscordMessage = BUSY,
            onFailure: FailureReporter = scope.failures,
        ): CompletableFuture<SculkResult<DiscordBot>> = scope.future { open(scope, backend, maxConcurrentHandlers, busy, onFailure) }
    }
}

/** Custom ids that cannot collide, for components a collector waits on. */
@SculkExperimental
public object InteractionIds {
    private val random = SecureRandom()

    /** `prefix:` followed by 16 random characters, at most 100 characters in all. */
    public fun unique(prefix: String): String {
        require(prefix.isNotEmpty() && prefix.length <= 80 && ':' !in prefix) { "A prefix is 1 to 80 characters without ':'." }
        val suffix = CharArray(16) { ALPHABET[random.nextInt(ALPHABET.length)] }
        return "$prefix:${String(suffix)}"
    }

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
}

private val BUSY = ClassicMessage("The bot is busy right now; try again in a moment.")

private class RunningBot(
    private val scope: SculkScope,
    private val backendName: String,
    private val maxConcurrentHandlers: Int,
    private val busy: DiscordMessage,
    private val onFailure: FailureReporter,
) : DiscordBot {
    private val running = AtomicInteger()

    @Volatile
    private var connection: DiscordConnection? = null

    @Volatile
    override var isClosed: Boolean = false
        private set

    private val commands = ConcurrentHashMap<String, suspend (CommandInteraction) -> Unit>()
    private val menus = ConcurrentHashMap<String, suspend (ContextMenuInteraction) -> Unit>()
    private val buttons = ConcurrentHashMap<String, suspend (ButtonInteraction) -> Unit>()
    private val selects = ConcurrentHashMap<String, suspend (SelectInteraction) -> Unit>()
    private val modals = ConcurrentHashMap<String, suspend (ModalSubmitInteraction) -> Unit>()
    private val waits = CopyOnWriteArrayList<Wait<*>>()

    private class Wait<T : Interaction>(val type: Class<T>, val customId: String, val filter: (T) -> Boolean) {
        val result = CompletableDeferred<T?>()

        fun offer(interaction: Interaction, id: String): Boolean {
            if (id != customId || !type.isInstance(interaction) || result.isCompleted) return false
            val typed = type.cast(interaction)
            return filter(typed) && result.complete(typed)
        }
    }

    fun attach(connection: DiscordConnection) {
        this.connection = connection
    }

    private fun connected(): SculkResult<DiscordConnection> =
        if (isClosed) SculkFailure.Closed("The Discord bot") else SculkResult.success(live())

    private fun live(): DiscordConnection {
        check(!isClosed) { "The Discord bot is closed." }
        return checkNotNull(connection) { "The Discord bot has not connected yet." }
    }

    override val selfId: Snowflake get() = live().selfId

    override suspend fun send(channelId: Snowflake, message: DiscordMessage): SculkResult<SentMessage> =
        when (val valid = message.validate()) {
            is SculkFailure -> valid
            is SculkResult.Success -> connected().flatMap { it.send(channelId, message) }
        }

    override suspend fun edit(channelId: Snowflake, messageId: Snowflake, message: DiscordMessage): SculkResult<SentMessage> =
        when (val valid = message.validate()) {
            is SculkFailure -> valid
            is SculkResult.Success -> connected().flatMap { it.edit(channelId, messageId, message) }
        }

    override suspend fun registerCommands(commands: List<DiscordCommandSpec>, guildId: Snowflake?): SculkResult<Unit> =
        when (val valid = CommandSet(commands).validate()) {
            is SculkFailure -> valid
            is SculkResult.Success -> connected().flatMap { it.registerCommands(valid.value, guildId) }
        }

    override suspend fun channel(id: Snowflake): SculkResult<ChannelInfo> = connected().flatMap { it.channel(id) }

    override fun onCommand(name: String, handler: suspend (CommandInteraction) -> Unit): SculkHandle = register(commands, name, handler)

    override fun onContextMenu(name: String, handler: suspend (ContextMenuInteraction) -> Unit): SculkHandle =
        register(menus, name, handler)

    override fun onButton(prefix: String, handler: suspend (ButtonInteraction) -> Unit): SculkHandle = register(buttons, prefix, handler)

    override fun onSelect(prefix: String, handler: suspend (SelectInteraction) -> Unit): SculkHandle = register(selects, prefix, handler)

    override fun onModal(prefix: String, handler: suspend (ModalSubmitInteraction) -> Unit): SculkHandle = register(modals, prefix, handler)

    private fun <T> register(map: ConcurrentHashMap<String, T>, key: String, handler: T): SculkHandle {
        require(key.isNotEmpty() && key.length <= DiscordLimits.CUSTOM_ID_MAX) { "A command name or prefix is 1 to 100 characters." }
        check(map.putIfAbsent(key, handler) == null) { "'$key' already has a handler." }
        return SculkHandle.once { map.remove(key, handler) }
    }

    override suspend fun awaitButton(
        customId: String,
        timeout: Duration,
        filter: (ButtonInteraction) -> Boolean,
    ): SculkResult<ButtonInteraction> = await(Wait(ButtonInteraction::class.java, customId, filter), timeout)

    override suspend fun awaitModal(
        customId: String,
        timeout: Duration,
        filter: (ModalSubmitInteraction) -> Boolean,
    ): SculkResult<ModalSubmitInteraction> = await(Wait(ModalSubmitInteraction::class.java, customId, filter), timeout)

    private suspend fun <T : Interaction> await(wait: Wait<T>, timeout: Duration): SculkResult<T> {
        connected().getOrElse { return it }
        waits += wait
        try {
            if (isClosed) return SculkFailure.Closed("The Discord bot")
            val outcome = withTimeoutOrNull(timeout) { wait.result.await() }
            return when {
                outcome != null -> SculkResult.success(outcome)
                wait.result.isCompleted -> SculkFailure.Closed("The Discord bot")
                else -> SculkFailure.Timeout("Waiting for '${wait.customId}'", timeout)
            }
        } finally {
            waits -= wait
        }
    }

    fun dispatch(interaction: Interaction) {
        if (isClosed) return
        val id = when (interaction) {
            is ComponentInteraction -> interaction.customId
            is ModalSubmitInteraction -> interaction.customId
            else -> null
        }
        if (id != null && waits.any { it.offer(interaction, id) }) return
        val run: (suspend () -> Unit)? = when (interaction) {
            is CommandInteraction -> commands[interaction.command]?.let { handler -> { handler(interaction) } }
            is ContextMenuInteraction -> menus[interaction.command]?.let { handler -> { handler(interaction) } }
            is ButtonInteraction -> longest(buttons, interaction.customId)?.let { handler -> { handler(interaction) } }
            is SelectInteraction -> longest(selects, interaction.customId)?.let { handler -> { handler(interaction) } }
            is ModalSubmitInteraction -> longest(modals, interaction.customId)?.let { handler -> { handler(interaction) } }
        }
        if (run == null || scope.isClosed) return
        if (running.incrementAndGet() > maxConcurrentHandlers) {
            running.decrementAndGet()
            scope.launch(Dispatchers.IO) { interaction.reply(busy, ephemeral = true) }
            return
        }
        try {
            scope.launch(Dispatchers.IO) {
                try {
                    run()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    onFailure.report(SculkFailure.OperationFailed("handle a Discord interaction", error))
                } finally {
                    running.decrementAndGet()
                }
            }
        } catch (closed: IllegalStateException) {
            running.decrementAndGet()
            throw closed
        }
    }

    private fun <T> longest(map: Map<String, T>, customId: String): T? {
        var best: String? = null
        for (prefix in map.keys) {
            val matches = customId == prefix || customId.startsWith("$prefix:")
            if (matches && (best == null || prefix.length > best.length)) best = prefix
        }
        return best?.let { map[it] }
    }

    override fun close() {
        synchronized(this) {
            if (isClosed) return
            isClosed = true
        }
        waits.forEach { it.result.complete(null) }
        connection?.close()
    }

    override fun toString(): String = "DiscordBot($backendName)"
}
