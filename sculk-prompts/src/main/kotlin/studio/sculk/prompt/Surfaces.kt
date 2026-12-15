package studio.sculk.prompt

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkInternal
import studio.sculk.chat.ChatInputs
import studio.sculk.chat.chatPrompt
import studio.sculk.dialog.Dialogs
import studio.sculk.dialog.dialog
import studio.sculk.inventory.Menus
import studio.sculk.inventory.confirm
import studio.sculk.inventory.pickOne
import studio.sculk.inventory.signPrompt
import studio.sculk.inventory.textPrompt
import studio.sculk.item.item
import studio.sculk.task.Answer
import studio.sculk.text.GlyphWidths
import studio.sculk.text.Text

/**
 * One place a question can be asked, for Sculk's companion modules such as `sculk-prompts-floodgate`. A surface
 * that cannot ask this player or this server answers [Answer.Reason.UNSUPPORTED] at once, and the next is tried.
 * Every member is called from a coroutine on any thread, so an implementation switches threads itself.
 */
@SculkInternal
public interface PromptSurfaceAdapter {
    /** Whether this surface can ask [question] on this server at all; asked before every question. */
    public fun canAsk(question: PromptQuestion<*>): Boolean

    /** Whether this surface asks [player] through Bedrock forms now; false by default. Any thread, without blocking. */
    public fun asksWithForms(player: Player): Boolean = false

    /** Asks [player] [question] and suspends until they answer, cancel or time out; unsupported by default. */
    public suspend fun text(player: Player, question: TextQuestion): Answer<String> = UNSUPPORTED

    /** Asks [player] to confirm [question] and suspends until they answer, cancel or time out; unsupported by default. */
    public suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> = UNSUPPORTED

    /** The index of the option chosen. */
    public suspend fun choose(player: Player, question: ChoiceQuestion<*>): Answer<Int> = UNSUPPORTED

    @SculkInternal
    public companion object {
        /** The answer of a surface that cannot ask: the next one is tried. */
        public val UNSUPPORTED: Answer.Cancelled = Answer.Cancelled(Answer.Reason.UNSUPPORTED)
    }
}

// Option labels enter templates as component placeholders, so a label built from data is never parsed.
private fun ChoiceQuestion<*>.optionValues(): Map<String, Any?> =
    values + options.mapIndexed { index, option -> "prompt_option_$index" to option.label }

internal class DialogSurface(private val dialogs: Dialogs, private val text: Text) : PromptSurfaceAdapter {
    override fun canAsk(question: PromptQuestion<*>): Boolean = dialogs.isAvailable

    override suspend fun text(player: Player, question: TextQuestion): Answer<String> {
        var typed = question.initial
        var problem: String? = null
        while (true) {
            val shownProblem = problem
            val spec = dialog(question.title) {
                if (shownProblem != null) paragraph("<prompt_problem>")
                text(ANSWER, question.label, typed, question.maxLength)
                button(question.submit)
                button(question.cancel)
            }
            val values = question.values + ("prompt_problem" to shownProblem?.let { text.render(it, "text" to typed) })
            val response = when (val answer = dialogs.ask(player, spec, values)) {
                is Answer.Given -> answer.value
                is Answer.Cancelled -> return answer
            }
            if (response.button !== spec.buttons.first()) return Answer.Cancelled(Answer.Reason.CLOSED)
            typed = response.text(ANSWER).orEmpty()
            problem = question.problem(typed) ?: return Answer.Given(typed)
        }
    }

    override suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> {
        val spec = dialog(question.title) {
            question.body?.let { paragraph(it) }
            button(question.yes)
            button(question.no)
        }
        return dialogs.confirm(player, spec, question.values)
    }

    override suspend fun choose(player: Player, question: ChoiceQuestion<*>): Answer<Int> {
        val spec = dialog(question.title) {
            question.body?.let { paragraph(it) }
            choice(CHOICE, "", question.options.indices.map { "$it" to "<prompt_option_$it>" })
            button(question.choose)
            button(question.cancel)
        }
        val response = when (val answer = dialogs.ask(player, spec, question.optionValues())) {
            is Answer.Given -> answer.value
            is Answer.Cancelled -> return answer
        }
        if (response.button !== spec.buttons.first()) return Answer.Cancelled(Answer.Reason.CLOSED)
        val index = response.choice(CHOICE)?.toIntOrNull() ?: return Answer.Cancelled(Answer.Reason.CLOSED)
        return Answer.Given(index)
    }

    private companion object {
        const val ANSWER = "answer"
        const val CHOICE = "option"
    }
}

internal class AnvilSurface(private val menus: Menus, private val text: Text) : PromptSurfaceAdapter {
    override fun canAsk(question: PromptQuestion<*>): Boolean =
        question is TextQuestion && question.maxLength <= PromptSurface.ANVIL_MAX_LENGTH

    override suspend fun text(player: Player, question: TextQuestion): Answer<String> = menus.ask(
        player,
        textPrompt(question.title) {
            initial = question.initial
            values = question.values
            text = this@AnvilSurface.text
            check { question.problem(it) }
        },
    )
}

internal class SignSurface(private val menus: Menus, private val text: Text) : PromptSurfaceAdapter {
    override fun canAsk(question: PromptQuestion<*>): Boolean = question is TextQuestion

    // The answer is the top line; the question fills the three below it, wrapped to a sign's width.
    override suspend fun text(player: Player, question: TextQuestion): Answer<String> {
        val title = PlainTextComponentSerializer.plainText().serialize(text.render(question.title, question.values))
        val below = GlyphWidths.DEFAULT.wrap(title, SIGN_WIDTH).take(3)
        val length = minOf(question.maxLength, MAX_SIGN_LINE)
        var typed = question.initial.take(length)
        while (true) {
            val lines = when (
                val answer = menus.ask(
                    player,
                    signPrompt {
                        lines = listOf(typed) + below.map { it.take(length) }
                        maxLength =
                            length
                    },
                )
            ) {
                is Answer.Given -> answer.value
                is Answer.Cancelled -> return answer
            }
            typed = lines.first().trim()
            val problem = question.problem(typed) ?: return Answer.Given(typed)
            player.sendMessage(text.render(problem, "text" to typed))
        }
    }

    private companion object {
        const val SIGN_WIDTH = 90
        const val MAX_SIGN_LINE = 384
    }
}

internal class MenuSurface(private val menus: Menus, private val text: Text) : PromptSurfaceAdapter {
    override fun canAsk(question: PromptQuestion<*>): Boolean = question !is TextQuestion

    override suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> =
        menus.confirm(player, question.title, question.values) {
            text = this@MenuSurface.text
            yes = item(Material.LIME_CONCRETE) { name = question.yes }
            no = item(Material.RED_CONCRETE) { name = question.no }
            info = question.body?.let { body -> item(Material.PAPER) { name = body } }
        }

    override suspend fun choose(player: Player, question: ChoiceQuestion<*>): Answer<Int> = menus.pickOne(
        player,
        question.title,
        question.options.indices.toList(),
        { index -> question.options[index].icon ?: item(Material.PAPER) { name = "<prompt_option_$index>" } },
        question.optionValues(),
    ) {
        text = this@MenuSurface.text
        info = question.body?.let { body -> item(Material.PAPER) { name = body } }
    }
}

internal class ChatSurface(private val chat: ChatInputs, private val text: Text) : PromptSurfaceAdapter {
    override fun canAsk(question: PromptQuestion<*>): Boolean =
        question !is TextQuestion || question.maxLength <= PromptSurface.CHAT_MAX_LENGTH

    override suspend fun text(player: Player, question: TextQuestion): Answer<String> = chat.ask(
        player,
        chatPrompt(question.title) {
            values = question.values
            timeout = question.timeout
            maxLength = question.maxLength
            text = this@ChatSurface.text
            check { question.problem(it) }
        },
    )

    override suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> {
        val asked = chatPrompt(question.title) {
            values = question.values
            timeout = question.timeout
            text = this@ChatSurface.text
            hint = question.body
            choice(text.render(question.yes, question.values), YES)
            choice(text.render(question.no, question.values), NO)
        }
        return when (val answer = chat.ask(player, asked)) {
            is Answer.Given -> Answer.Given(answer.value == YES)
            is Answer.Cancelled -> answer
        }
    }

    override suspend fun choose(player: Player, question: ChoiceQuestion<*>): Answer<Int> {
        val asked = chatPrompt(question.title) {
            values = question.values
            timeout = question.timeout
            text = this@ChatSurface.text
            hint = question.body
            question.options.forEachIndexed { index, option -> choice(option.label, "${index + 1}") }
        }
        return when (val answer = chat.ask(player, asked)) {
            is Answer.Given -> Answer.Given(answer.value.toInt() - 1)
            is Answer.Cancelled -> answer
        }
    }

    private companion object {
        const val YES = "yes"
        const val NO = "no"
    }
}
