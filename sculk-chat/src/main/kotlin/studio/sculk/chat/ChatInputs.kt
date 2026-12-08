package studio.sculk.chat

import io.papermc.paper.event.player.AsyncChatEvent
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.paper.ClickCallbacks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import studio.sculk.task.Answer
import studio.sculk.task.AnswerOnce
import studio.sculk.text.CallbackOptions
import studio.sculk.text.ChatPageLabels
import studio.sculk.text.ChatPages
import studio.sculk.text.GlyphWidths
import studio.sculk.text.Text
import studio.sculk.text.onClick
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** One answer a [ChatPrompt] offers as a clickable line showing [label]; [value] is what choosing it answers. */
@SculkExperimental
public class ChatChoice(public val label: Component, public val value: String) {
    override fun toString(): String = "ChatChoice($value)"
}

/**
 * A question asked in chat: the player's next chat message answers it and is never shown to anyone. See
 * [ChatInputs.ask]; build one with [chatPrompt].
 */
@SculkExperimental
public class ChatPrompt internal constructor(
    /** The question, a trusted MiniMessage template. */
    public val question: String,
    internal val values: Map<String, Any?>,
    /** How long the player has to answer. */
    public val timeout: Duration,
    /** A message that cancels the ask, compared ignoring case; null for none. */
    public val cancelWord: String?,
    /** The longest answer taken, in characters. */
    public val maxLength: Int,
    /** Whether other players' chat is kept from the player while they answer. */
    public val hideChat: Boolean,
    internal val check: ((String) -> String?)?,
    /** The answers offered as clickable lines; empty for free text. */
    public val choices: List<ChatChoice>,
    /** Choices shown on one page before arrows appear. */
    public val perPage: Int,
    /** The line under the question; null for none. */
    public val hint: String?,
    /** Shown when an answer is refused for its length or for not being a choice. */
    public val refused: String,
    internal val text: Text,
    internal val labels: ChatPageLabels,
    internal val widths: GlyphWidths,
) {
    /** What [typed] does to this ask: answers it, cancels it, or is refused with a message to show. */
    internal fun read(typed: String): ChatReply {
        val answer = typed.trim()
        if (cancelWord != null && answer.equals(cancelWord, ignoreCase = true)) return ChatReply.Cancel
        if (choices.isNotEmpty()) {
            val chosen =
                answer.toIntOrNull()?.let { choices.getOrNull(it - 1) }
                    ?: choices.firstOrNull { it.value.equals(answer, ignoreCase = true) }
            return chosen?.let { ChatReply.Answer(it.value) } ?: ChatReply.Refused(text.render(refused, "text" to answer))
        }
        if (answer.isEmpty() || answer.length > maxLength) return ChatReply.Refused(text.render(refused, "text" to answer))
        val problem = check?.invoke(answer) ?: return ChatReply.Answer(answer)
        return ChatReply.Refused(text.render(problem, "text" to answer))
    }
}

/** What a chat message does to an open ask. */
internal sealed interface ChatReply {
    data class Answer(val value: String) : ChatReply

    data object Cancel : ChatReply

    class Refused(val message: Component) : ChatReply
}

/** Builds a [ChatPrompt]; see [chatPrompt]. */
@SculkExperimental
public class ChatPromptBuilder internal constructor(private val question: String) {
    private var check: ((String) -> String?)? = null
    private val choices = mutableListOf<(Text) -> ChatChoice>()

    /** Placeholders for the question, never parsed as markup. */
    public var values: Map<String, Any?> = emptyMap()

    /** How long the player has to answer; then the ask ends with [Answer.Reason.TIMED_OUT]. */
    public var timeout: Duration = 60.seconds

    /** A message that cancels the ask, compared ignoring case; null for none. */
    public var cancelWord: String? = "cancel"

    /** The longest answer taken, 1 to 256 characters, the chat limit. */
    public var maxLength: Int = 256

    /** Whether other players' chat is kept from the player while they answer. */
    public var hideChat: Boolean = true

    /** Choices shown on one page before arrows appear. */
    public var perPage: Int = 8

    /** The line under the question, a template with the values and the cancel word as `<cancel>`; null for none. */
    public var hint: String? = "<muted>Type your answer in chat, or <cancel> to cancel."

    /** Shown when an answer is too long, empty or not one of the choices; the answer is `<text>`, never parsed. */
    public var refused: String = "<danger>That is not an answer here."

    /** Renders the question, hint and messages. */
    public var text: Text = Text.DEFAULT

    /** The words on the choices' page arrows. */
    public var labels: ChatPageLabels = ChatPageLabels()

    /** Glyph widths for laying out the page arrows. */
    public var widths: GlyphWidths = GlyphWidths.DEFAULT

    /**
     * Checks an answer: return null to take it, or a template to show and keep waiting, in which the answer is
     * `<text>`, a placeholder never parsed as markup. Runs on the player's thread.
     */
    public fun check(check: (String) -> String?) {
        this.check = check
    }

    /** Offers [value] as a clickable line showing [label], a trusted template; typing its number or value answers too. */
    public fun choice(label: String, value: String) {
        choices += { text -> ChatChoice(text.render(label), value) }
    }

    /** Offers [value] as a clickable line showing [label], such as a rendered name; typing its number or value answers too. */
    public fun choice(label: Component, value: String) {
        choices += { ChatChoice(label, value) }
    }

    internal fun build(): ChatPrompt {
        require(maxLength in 1..256) { "a chat answer is 1 to 256 characters long, not $maxLength" }
        require(timeout.isPositive()) { "a chat prompt needs a positive timeout, not $timeout" }
        require(perPage >= 1) { "a chat page shows at least one choice, not $perPage" }
        val offered = choices.map { it(text) }
        require(offered.map { it.value }.distinct().size == offered.size) { "each choice value may appear once" }
        return ChatPrompt(
            question, values.toMap(), timeout, cancelWord, maxLength, hideChat, check, offered, perPage, hint, refused, text,
            labels, widths,
        )
    }
}

/**
 * Declares a question asked in chat:
 *
 * ```kotlin
 * val name = chatInputs.ask(player, chatPrompt("<primary>Name your town?") {
 *     maxLength = 24
 *     check { if (towns.exists(it)) "<danger><text> is taken" else null }
 * })
 * ```
 */
@SculkExperimental
public fun chatPrompt(question: String, build: ChatPromptBuilder.() -> Unit = {}): ChatPrompt =
    ChatPromptBuilder(question).apply(build).build()

/** The [ChatInputs] of [runtime]'s plugin: made on the first call, the same instance on every later one, closed with the runtime. */
@SculkExperimental
public fun ChatInputs(runtime: PaperRuntime): ChatInputs =
    runtime.service(ChatInputs::class) { ChatInputs(runtime, runtime.scope.resources) }

/**
 * Asks players questions they answer in chat. Their answer is taken from the chat event before any chat
 * plugin sees it and is never broadcast. Works beside `Chat` and any other chat plugin, which never see the
 * answering message. Thread-safe.
 */
@SculkExperimental
public class ChatInputs internal constructor(private val runtime: PaperRuntime, private val scope: ResourceScope) {
    private class Asking(val prompt: ChatPrompt, val asked: AnswerOnce<String>)

    private val asking = ConcurrentHashMap<UUID, Asking>()

    @Volatile private var closed = false

    private val listener = object : Listener {
        // LOWEST and regardless of cancellation: an answer must never reach a chat plugin or another player.
        @EventHandler(priority = EventPriority.LOWEST)
        fun onChat(event: AsyncChatEvent) {
            event.viewers().removeIf { it is Player && it !== event.player && asking[it.uniqueId]?.prompt?.hideChat == true }
            val entry = asking[event.player.uniqueId] ?: return
            event.isCancelled = true
            val typed = event.signedMessage().message()
            val player = event.player
            runtime.ownerTasks.onEntity(player) {
                when (val reply = entry.prompt.read(typed)) {
                    is ChatReply.Answer -> entry.asked.answer(reply.value)
                    ChatReply.Cancel -> entry.asked.cancel(Answer.Reason.CLOSED)
                    is ChatReply.Refused -> if (!entry.asked.isSettled) player.sendMessage(reply.message)
                }
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            asking.remove(event.player.uniqueId)?.asked?.cancel(Answer.Reason.LEFT)
        }
    }

    init {
        runtime.plugin.server.pluginManager.registerEvents(listener, runtime.plugin)
        scope.onClose {
            closed = true
            HandlerList.unregisterAll(listener)
            asking.values.forEach { it.asked.cancel(Answer.Reason.SHUT_DOWN) }
            asking.clear()
        }
    }

    /** Whether [player] is answering a question in chat now. */
    public fun isAsking(player: Player): Boolean = asking.containsKey(player.uniqueId)

    /**
     * Asks [player] [prompt]'s question in chat, from a coroutine on any thread, and returns their answer. A
     * message that the prompt's check or choices refuse is answered with the refusal and the ask goes on. Ends
     * with [Answer.Cancelled] for the cancel word ([Answer.Reason.CLOSED]), a newer ask for the same player
     * ([Answer.Reason.REPLACED]), leaving ([Answer.Reason.LEFT]), the timeout ([Answer.Reason.TIMED_OUT]) or
     * the runtime closing ([Answer.Reason.SHUT_DOWN]). Cancelling the caller ends the ask.
     */
    public suspend fun ask(player: Player, prompt: ChatPrompt): Answer<String> {
        if (closed) return Answer.Cancelled(Answer.Reason.SHUT_DOWN)
        val asked = AnswerOnce<String>()
        val entry = Asking(prompt, asked)
        asking.put(player.uniqueId, entry)?.asked?.cancel(Answer.Reason.REPLACED)
        val clicks = scope.child("chat-prompt")
        try {
            if (!player.isOnline) asked.cancel(Answer.Reason.LEFT) else show(player, prompt, asked, clicks)
            return coroutineScope {
                val timer = launch {
                    delay(prompt.timeout)
                    asked.cancel(Answer.Reason.TIMED_OUT)
                }
                try {
                    asked.await()
                } finally {
                    timer.cancel()
                }
            }
        } finally {
            asking.remove(player.uniqueId, entry)
            clicks.close()
        }
    }

    private fun show(player: Player, prompt: ChatPrompt, asked: AnswerOnce<String>, clicks: ResourceScope) {
        player.sendMessage(prompt.text.render(prompt.question, prompt.values))
        if (prompt.choices.isNotEmpty()) {
            val callbacks = ClickCallbacks(runtime)
            ChatPages(
                prompt.choices,
                prompt.perPage,
                prompt.widths,
                prompt.labels,
            ).show(player, 0, callbacks, clicks, player = player.uniqueId) { choice ->
                val number = prompt.choices.indexOf(choice) + 1
                val pick = callbacks.register(CallbackOptions(uses = 1, player = player.uniqueId), clicks) { asked.answer(choice.value) }
                prompt.text.render(
                    "<primary><number>.</primary> <choice>",
                    "number" to number,
                    "choice" to choice.label,
                )
                    .onClick(pick.action)
            }
        }
        prompt.hint?.let { hint -> player.sendMessage(prompt.text.render(hint, prompt.values + ("cancel" to prompt.cancelWord.orEmpty()))) }
    }
}
