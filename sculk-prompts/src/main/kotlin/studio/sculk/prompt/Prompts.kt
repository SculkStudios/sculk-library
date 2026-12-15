package studio.sculk.prompt

import kotlinx.coroutines.withTimeoutOrNull
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.chat.ChatInputs
import studio.sculk.dialog.Dialogs
import studio.sculk.inventory.Menus
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import studio.sculk.task.Answer
import studio.sculk.text.Text

/**
 * Asks players questions on the best surface there is for them: each question goes to the first of the
 * surfaces, in order, that this server has and that can ask it, so the same call shows a Bedrock form to a
 * Bedrock player (with `sculk-prompts-floodgate`), a dialog on Paper 1.21.7 and later, an anvil or a menu before that, and chat where nothing
 * else fits. Every surface takes and refuses
 * the same answers and ends with the same [Answer]. Called from a coroutine on any thread; cancelling the
 * caller closes what was shown. `FakePrompts` in the `testing` package answers questions without a server.
 */
@SculkExperimental
public interface Prompts {
    /**
     * Asks [player] for a line of text: a dialog field, an anvil while it is at most 50 characters, a sign,
     * then chat while it is at most 256. An answer [TextQuestion.problem] refuses is shown the problem and asked
     * again. Ends with [Answer.Cancelled] when the player cancels or closes what was shown
     * ([Answer.Reason.CLOSED]), something replaces it ([Answer.Reason.REPLACED]), they leave
     * ([Answer.Reason.LEFT]), the timeout passes ([Answer.Reason.TIMED_OUT]) or the runtime closes
     * ([Answer.Reason.SHUT_DOWN]), and with [Answer.Reason.UNSUPPORTED] when no allowed surface can ask it.
     * Call from a coroutine on any thread: what is shown opens on [player]'s own thread, and the caller
     * resumes in its own context.
     */
    public suspend fun text(player: Player, question: TextQuestion): Answer<String>

    /** Asks [player] yes or no, in a dialog, a menu, then chat, from any thread as [text] does; ends as [text] does. */
    public suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean>

    /**
     * Asks [player] for one of the question's options, in a dialog, a menu of pages, then chat, from any thread
     * as [text] does; ends as [text] does.
     */
    public suspend fun <T> choose(player: Player, question: ChoiceQuestion<T>): Answer<T>

    /**
     * Whether [player] is asked through Bedrock forms: they joined from Bedrock, Floodgate is installed and enabled,
     * and `sculk-prompts-floodgate` is shaded with [PromptSurface.BEDROCK_FORM] among the surfaces. False by default.
     * Any thread, without blocking; a Floodgate that enables late is found on a later call.
     */
    public fun usesBedrockForms(player: Player): Boolean = false
}

/** Asks [player] for text titled [title], configured by [build]; see [Prompts.text]. */
@SculkExperimental
public suspend fun Prompts.text(player: Player, title: String, build: TextQuestionBuilder.() -> Unit = {}): Answer<String> =
    text(player, textQuestion(title, build))

/** Asks [player] yes or no, titled [title], configured by [build]; see [Prompts.confirm]. */
@SculkExperimental
public suspend fun Prompts.confirm(player: Player, title: String, build: ConfirmQuestionBuilder.() -> Unit = {}): Answer<Boolean> =
    confirm(player, confirmQuestion(title, build))

/**
 * The [Prompts] of [runtime]'s plugin, asking on [surfaces] in their order: made on the first call, the same
 * instance on every later one. Leave a surface out to never ask there, such as [PromptSurface.CHAT] on a server
 * whose chat plugin must see every message. Only the first call configures it: a later call naming any option
 * throws [IllegalStateException]. Throws [IllegalArgumentException] for no surfaces or one named twice.
 */
@SculkExperimental
public fun Prompts(runtime: PaperRuntime, surfaces: List<PromptSurface>? = null, text: Text? = null): Prompts {
    var made = false
    val prompts = runtime.service(PaperPrompts::class) {
        made = true
        val order = surfaces ?: PromptSurface.entries
        require(order.isNotEmpty() && order.distinct().size == order.size) { "name each prompt surface at most once, not $order" }
        val shown = text ?: Text.DEFAULT
        val menus = Menus(runtime)
        PaperPrompts(
            order.mapNotNull { surface ->
                when (surface) {
                    PromptSurface.BEDROCK_FORM -> bedrockSurface(runtime, shown)
                    PromptSurface.DIALOG -> DialogSurface(Dialogs(runtime), shown)
                    PromptSurface.ANVIL -> AnvilSurface(menus, shown)
                    PromptSurface.SIGN -> SignSurface(menus, shown)
                    PromptSurface.MENU -> MenuSurface(menus, shown)
                    PromptSurface.CHAT -> ChatSurface(ChatInputs(runtime), shown)
                }
            },
        )
    }
    check(made || (surfaces == null && text == null)) { "Prompts for this plugin already exist; configure them on the first call only." }
    return prompts
}

// Bedrock forms live in sculk-prompts-floodgate, which compiles against Floodgate: found by name when the plugin
// shades it, and left out otherwise, so this module never depends on a plugin API.
private fun bedrockSurface(runtime: PaperRuntime, text: Text): PromptSurfaceAdapter? {
    val type = try {
        Class.forName(BEDROCK_SURFACE, true, PromptSurfaceAdapter::class.java.classLoader)
    } catch (missing: ClassNotFoundException) {
        return null
    }
    return type.getConstructor(PaperRuntime::class.java, Text::class.java).newInstance(runtime, text) as PromptSurfaceAdapter
}

private const val BEDROCK_SURFACE = "studio.sculk.prompt.floodgate.BedrockFormSurface"

internal class PaperPrompts(private val surfaces: List<PromptSurfaceAdapter>) : Prompts {
    override suspend fun text(player: Player, question: TextQuestion): Answer<String> = ask(question) { it.text(player, question) }

    override suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> = ask(question) {
        it.confirm(player, question)
    }

    override suspend fun <T> choose(player: Player, question: ChoiceQuestion<T>): Answer<T> =
        when (val index = ask(question) { it.choose(player, question) }) {
            is Answer.Given -> Answer.Given(question.options[index.value].value)
            is Answer.Cancelled -> index
        }

    override fun usesBedrockForms(player: Player): Boolean = surfaces.any { it.asksWithForms(player) }

    // A surface that turns out not to exist here answers UNSUPPORTED at once, and the next one is tried.
    private suspend fun <T> ask(question: PromptQuestion<*>, ask: suspend (PromptSurfaceAdapter) -> Answer<T>): Answer<T> {
        for (surface in surfaces) {
            if (!surface.canAsk(question)) continue
            val answer = withTimeoutOrNull(question.timeout) { ask(surface) } ?: Answer.Cancelled(Answer.Reason.TIMED_OUT)
            if (answer is Answer.Cancelled && answer.reason == Answer.Reason.UNSUPPORTED) continue
            return answer
        }
        return Answer.Cancelled(Answer.Reason.UNSUPPORTED)
    }
}
