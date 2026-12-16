package studio.sculk.prompt

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.prompt.testing.FakePrompts
import studio.sculk.task.Answer
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class PromptsTest {
    private val id = UUID.randomUUID()
    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        if (method.name == "getUniqueId") id else null
    } as Player

    /** A surface that records being asked and answers with [answer]. */
    private class Stub(
        val name: String,
        val asks: (PromptQuestion<*>) -> Boolean,
        val answer: suspend () -> Answer<*>,
        val log: MutableList<String>,
    ) : PromptSurfaceAdapter {
        override fun canAsk(question: PromptQuestion<*>): Boolean = asks(question)

        // Each test answers with the type its question asks for.
        @Suppress("UNCHECKED_CAST")
        private suspend fun <T> reply(): Answer<T> {
            log += name
            return answer() as Answer<T>
        }

        override suspend fun text(player: Player, question: TextQuestion): Answer<String> = reply()

        override suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> = reply()

        override suspend fun choose(player: Player, question: ChoiceQuestion<*>): Answer<Int> = reply()
    }

    private val log = mutableListOf<String>()

    private fun stub(name: String, answer: Answer<*>, asks: (PromptQuestion<*>) -> Boolean = { true }) = Stub(name, asks, { answer }, log)

    @Test
    fun `a question goes to the first surface that can ask it`() = runTest {
        val prompts = PaperPrompts(
            listOf(
                stub("anvil", Answer.Given("anvil"), asks = { it is TextQuestion && it.maxLength <= 50 }),
                stub("chat", Answer.Given("chat")),
            ),
        )
        assertEquals(Answer.Given("anvil"), prompts.text(player, textQuestion("Name?")))
        assertEquals(Answer.Given("chat"), prompts.text(player, textQuestion("Story?") { maxLength = 200 }))
        assertEquals(listOf("anvil", "chat"), log)
    }

    @Test
    fun `a surface the server lacks passes the question to the next`() = runTest {
        val prompts = PaperPrompts(listOf(stub("dialog", Answer.Cancelled(Answer.Reason.UNSUPPORTED)), stub("menu", Answer.Given(true))))
        assertEquals(Answer.Given(true), prompts.confirm(player, confirmQuestion("Sure?")))
        assertEquals(listOf("dialog", "menu"), log)
    }

    @Test
    fun `a player closing a surface ends the ask without trying another`() = runTest {
        val prompts = PaperPrompts(listOf(stub("dialog", Answer.Cancelled(Answer.Reason.CLOSED)), stub("chat", Answer.Given(true))))
        assertEquals(Answer.Cancelled(Answer.Reason.CLOSED), prompts.confirm(player, confirmQuestion("Sure?")))
        assertEquals(listOf("dialog"), log)
    }

    @Test
    fun `no surface able to ask answers unsupported`() = runTest {
        val prompts = PaperPrompts(listOf(stub("anvil", Answer.Given("x"), asks = { false })))
        assertEquals(Answer.Cancelled(Answer.Reason.UNSUPPORTED), prompts.text(player, textQuestion("Name?")))
    }

    @Test
    fun `a choice answers the option at the index the surface chose`() = runTest {
        val prompts = PaperPrompts(listOf(stub("menu", Answer.Given(1))))
        val question = choiceQuestion<String>("Colour?") {
            option("red", "<red>Red")
            option("blue", Component.text("Blue"))
        }
        assertEquals(Answer.Given("blue"), prompts.choose(player, question))
    }

    @Test
    fun `an ask past its timeout is cancelled as timed out`() = runTest {
        val prompts = PaperPrompts(listOf(Stub("chat", { true }, { awaitCancellation() }, log)))
        assertEquals(Answer.Cancelled(Answer.Reason.TIMED_OUT), prompts.text(player, textQuestion("Name?") { timeout = 0.1.seconds }))
    }

    @Test
    fun `every surface refuses the same text answers`() {
        val question = textQuestion("Name?") {
            maxLength = 5
            check { if (it == "admin") "<danger><text> is reserved" else null }
        }
        assertEquals("<danger>At most 5 characters.", question.problem("toolong"))
        assertEquals("<danger>Type an answer.", question.problem("  "))
        assertEquals("<danger><text> is reserved", question.problem("admin"))
        assertNull(question.problem("Daisy"))
        assertNull(textQuestion("Note?") { allowEmpty = true }.problem(""))
    }

    @Test
    fun `questions refuse what no surface can honour`() {
        assertThrows<IllegalArgumentException> { textQuestion("x") { maxLength = 0 } }
        assertThrows<IllegalArgumentException> {
            textQuestion("x") {
                maxLength = 3
                initial = "four"
            }
        }
        assertThrows<IllegalArgumentException> { choiceQuestion<String>("x") {} }
        assertThrows<IllegalArgumentException> { confirmQuestion("x") { timeout = 0.seconds } }
    }

    @Test
    fun `a second question to a player of the fake replaces the first and leaves other players' questions open`() = runTest {
        val other = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            if (method.name == "getUniqueId") UUID(0, 1) else null
        } as Player
        val prompts = FakePrompts()
        fun ask(who: Player, title: String) = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { prompts.confirm(who, title) }
        val first = ask(player, "First?")
        val theirs = ask(other, "Theirs?")
        val second = ask(player, "Second?")
        assertEquals(listOf("Theirs?", "Second?"), prompts.open.map { it.question.title })
        assertEquals(Answer.Cancelled(Answer.Reason.REPLACED), first.await())
        prompts.confirms.forEach { it.answer(true) }
        assertEquals(listOf(Answer.Given(true), Answer.Given(true)), listOf(theirs.await(), second.await()))
    }

    @Test
    fun `the fake answers as the player would and refuses what the question refuses`() = runTest {
        val prompts = FakePrompts()
        val name = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            prompts.text(player, "Name?") { maxLength = 5 }
        }
        val asked = prompts.texts.single()
        assertEquals("<danger>At most 5 characters.", asked.answer("toolong"))
        assertFalse(asked.isSettled)
        assertNull(asked.answer("Daisy"))
        assertEquals(Answer.Given("Daisy"), name.await())

        val colour = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            prompts.choose(player, choiceQuestion<String>("Colour?") { option("red", "Red") })
        }
        assertThrows<IllegalArgumentException> { prompts.choices.single().pick(3) }
        prompts.choices.single().pick(0)
        assertEquals(Answer.Given("red"), colour.await())

        val sure = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { prompts.confirm(player, "Sure?") }
        prompts.confirms.single().cancel(Answer.Reason.LEFT)
        assertEquals(Answer.Cancelled(Answer.Reason.LEFT), sure.await())

        assertEquals(
            """
            text 'Name?' -> answered Daisy
            choose(1) 'Colour?' -> answered red
            confirm 'Sure?' -> cancelled LEFT
            """.trimIndent(),
            prompts.snapshot(),
        )
    }
}
