@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.itest.dialogs

import kotlinx.coroutines.async
import kotlinx.coroutines.future.asCompletableFuture
import org.bukkit.entity.Player
import studio.sculk.chat.ChatInputs
import studio.sculk.chat.chatPrompt
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.BotEvent
import studio.sculk.paper.PaperRuntime
import studio.sculk.prompt.Prompts
import studio.sculk.prompt.choiceQuestion
import studio.sculk.prompt.text
import studio.sculk.task.Answer
import java.util.concurrent.TimeUnit

val PROMPT_CHECKS = listOf(
    "a-text-prompt-asks-on-the-best-surface-and-refuses-what-its-check-refuses",
    "a-long-text-prompt-skips-the-anvil",
    "a-choice-prompt-answers-the-option-picked",
    "a-chat-answer-is-never-broadcast-and-the-cancel-word-cancels",
    "a-chat-choice-answers-by-click",
)

/** Surface-adaptive prompts against a real client: a dialog where the server has dialogs, an anvil, a menu and chat before. */
class PromptChecks(
    private val sculk: PaperRuntime,
    private val dialogsAvailable: Boolean,
    private val verdict: (String, () -> Pair<Boolean, String>) -> Unit,
) {
    private val prompts = Prompts(sculk)
    private val chat = ChatInputs(sculk)

    private fun <T> answer(ask: suspend () -> Answer<T>) = sculk.scope.async { ask() }.asCompletableFuture()

    fun run(player: Player, bot: BotDriver) {
        verdict("a-text-prompt-asks-on-the-best-surface-and-refuses-what-its-check-refuses") {
            val asked = answer {
                prompts.text(player, "Town name") { check { if (it == "admin") "<red><text> is reserved" else null } }
            }
            if (dialogsAvailable) {
                bot.await("DIALOG") { it.fields[0] == "Town name" }
                bot.answerDialog("Done", "answer" to "admin")
                bot.await("DIALOG") { it.fields[0] == "Town name" }
                bot.answerDialog("Done", "answer" to "Daisy")
            } else {
                bot.await("WINDOW") { it.fields[1] == "ANVIL" && it.fields[2] == "Town name" }
                bot.rename("admin")
                bot.awaitSlot(2, "admin")
                bot.click(2)
                bot.rename("Daisy")
                bot.awaitSlot(2, "Daisy")
                bot.click(2)
                bot.await("CLOSED")
            }
            val given = asked.get(15, TimeUnit.SECONDS)
            (given == Answer.Given("Daisy")) to "answered $given"
        }
        verdict("a-long-text-prompt-skips-the-anvil") {
            val asked = answer { prompts.text(player, "Your story") { maxLength = 100 } }
            if (dialogsAvailable) {
                bot.await("DIALOG") { it.fields[0] == "Your story" }
                bot.answerDialog("Done", "answer" to "Once upon a time")
            } else {
                // 1.21.4 has no client-only sign editor, so the question reaches chat.
                bot.await("CHAT") { it.fields[0] == "Your story" }
                bot.chat("Once upon a time")
            }
            val given = asked.get(15, TimeUnit.SECONDS)
            (given == Answer.Given("Once upon a time")) to "answered $given"
        }
        verdict("a-choice-prompt-answers-the-option-picked") {
            val question = choiceQuestion<String>("Colour?") {
                option("red", "Red")
                option("blue", "Blue")
            }
            val asked = answer { prompts.choose(player, question) }
            if (dialogsAvailable) {
                bot.await("DIALOG") { it.fields[0] == "Colour?" }
                bot.answerDialog("Choose", "option" to "1")
            } else {
                bot.await("WINDOW") { it.fields[2] == "Colour?" }
                bot.await("CONTENT")
                bot.click(1)
                bot.await("CLOSED")
            }
            val given = asked.get(15, TimeUnit.SECONDS)
            (given == Answer.Given("blue")) to "answered $given"
        }
        verdict("a-chat-answer-is-never-broadcast-and-the-cancel-word-cancels") {
            val asked = answer { chat.ask(player, chatPrompt("Secret word?")) }
            bot.await("CHAT") { it.fields[0] == "Secret word?" }
            bot.chat("swordfish")
            val given = asked.get(15, TimeUnit.SECONDS)
            val broadcast = bot.sees("PLAYERCHAT", 1_500) { "swordfish" in it.fields[0] }
            val cancelled = answer { chat.ask(player, chatPrompt("Another?")) }
            bot.await("CHAT") { it.fields[0] == "Another?" }
            bot.chat("CANCEL")
            val ended = cancelled.get(15, TimeUnit.SECONDS)
            (given == Answer.Given("swordfish") && !broadcast && ended == Answer.Cancelled(Answer.Reason.CLOSED)) to
                "answered $given, broadcast $broadcast, cancel gave $ended"
        }
        verdict("a-chat-choice-answers-by-click") {
            val asked = answer {
                chat.ask(
                    player,
                    chatPrompt("Pick a side") {
                        choice("North", "north")
                        choice("South", "south")
                    },
                )
            }
            bot.await("CHAT") { it.fields[0] == "Pick a side" }
            bot.await("CHATCLICK")
            val south = bot.await("CHATCLICK")
            press(bot, south)
            val given = asked.get(15, TimeUnit.SECONDS)
            (given == Answer.Given("south")) to "answered $given via $south"
        }
    }

    private fun press(bot: BotDriver, shown: BotEvent) {
        Thread.sleep(HUMAN_DELAY_MILLIS)
        when (shown.fields[0]) {
            "custom" -> bot.customClick(shown.fields[1])
            "run_command" -> bot.command(shown.fields[1])
            else -> error("unexpected click $shown")
        }
    }

    private companion object {
        const val HUMAN_DELAY_MILLIS = 300L
    }
}
