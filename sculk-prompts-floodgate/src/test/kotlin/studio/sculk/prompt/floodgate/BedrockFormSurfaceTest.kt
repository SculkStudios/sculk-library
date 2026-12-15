package studio.sculk.prompt.floodgate

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player
import org.geysermc.cumulus.component.InputComponent
import org.geysermc.cumulus.component.LabelComponent
import org.geysermc.cumulus.form.Form
import org.geysermc.cumulus.form.impl.FormDefinition
import org.geysermc.cumulus.form.impl.FormDefinitions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.floodgate.testing.FakeBedrockPlayers
import studio.sculk.prompt.choiceQuestion
import studio.sculk.prompt.confirmQuestion
import studio.sculk.prompt.textQuestion
import studio.sculk.task.Answer
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.UUID

/** Questions as Bedrock forms: who is asked there, what each form shows, and how every way it ends is answered. */
class BedrockFormSurfaceTest {
    private val players = FakeBedrockPlayers()
    private val forms = RecordingForms()
    private val surface = BedrockFormSurface({ BedrockFormSurface.Bedrock(players, forms) }, Text.DEFAULT)

    private val bedrockId = UUID.randomUUID()
    private val bedrock = player(bedrockId).also { players.join(bedrockId) }
    private val java = player(UUID.randomUUID())

    /** Records each form sent and holds its answer callback for the test to answer as the player. */
    private class RecordingForms : BedrockForms {
        val sent = mutableListOf<Any>()
        var answer: ((Any?) -> Unit)? = null
        val closed = mutableListOf<UUID>()
        var refuse = false
        var failure: Exception? = null

        // Each test answers with the type its form asks for.
        @Suppress("UNCHECKED_CAST")
        private fun <T> record(form: Any, answered: (T?) -> Unit): Boolean {
            failure?.let { throw it }
            if (refuse) return false
            sent += form
            answer = { answered(it as T?) }
            return true
        }

        override fun text(player: UUID, form: TextForm, answered: (String?) -> Unit): Boolean = record(form, answered)

        override fun confirm(player: UUID, form: ConfirmForm, answered: (Boolean?) -> Unit): Boolean = record(form, answered)

        override fun choose(player: UUID, form: ChoiceForm, answered: (Int?) -> Unit): Boolean = record(form, answered)

        override fun close(player: UUID) {
            closed += player
        }
    }

    @Test
    fun `a Java player is never asked on Bedrock, so the next surface asks them`() = runTest {
        assertEquals(Answer.Cancelled(Answer.Reason.UNSUPPORTED), surface.confirm(java, confirmQuestion("Sure?")))
        assertTrue(forms.sent.isEmpty())
    }

    @Test
    fun `without Floodgate the surface asks no one`() {
        val missing = BedrockFormSurface({ null }, Text.DEFAULT)
        assertFalse(missing.canAsk(confirmQuestion("Sure?")))
        assertTrue(surface.canAsk(textQuestion("Name?") { maxLength = 30_000 }), "a form field has no length limit of its own")
    }

    @Test
    fun `a refused text answer is asked again with its problem above the field and the text kept`() = runTest {
        val question = textQuestion("<primary>Name your <thing>") {
            values = mapOf("thing" to "<red>town")
            label = "Name"
            check { if (it.length < 3) "<danger><text> is too short" else null }
        }
        val asked = async(start = CoroutineStart.UNDISPATCHED) { surface.text(bedrock, question) }
        val first = forms.sent.single() as TextForm
        assertEquals("Name your <red>town", plain(first.title), "a value is shown as text, never parsed")
        assertTrue(first.title.startsWith("§"), "the theme's colour is kept as Bedrock's nearest: ${first.title}")
        assertNull(first.problem)
        assertEquals("Name", first.label)
        forms.answer?.invoke("ab")
        yield()
        val second = forms.sent.last() as TextForm
        assertEquals("ab", second.initial)
        assertEquals("ab is too short", plain(second.problem.orEmpty()))
        forms.answer?.invoke("Sculkton")
        assertEquals(Answer.Given("Sculkton"), asked.await())
    }

    @Test
    fun `confirm answers which button was pressed and closing the form answers closed`() = runTest {
        val yes = async(start = CoroutineStart.UNDISPATCHED) {
            surface.confirm(bedrock, confirmQuestion("Delete <name>?") { values = mapOf("name" to "Home") })
        }
        val form = forms.sent.single() as ConfirmForm
        assertEquals(listOf("Delete Home?", "", "Confirm", "Cancel"), listOf(form.title, form.body, form.yes, form.no).map(::plain))
        forms.answer?.invoke(true)
        assertEquals(Answer.Given(true), yes.await())
        val closed = async(start = CoroutineStart.UNDISPATCHED) { surface.confirm(bedrock, confirmQuestion("Sure?")) }
        forms.answer?.invoke(null)
        assertEquals(Answer.Cancelled(Answer.Reason.CLOSED), closed.await())
    }

    @Test
    fun `choose shows one button per option and refuses a button the form never had`() = runTest {
        val question = choiceQuestion<String>("Warp") {
            option("spawn", "Spawn")
            option("mine", Component.text("Mine", NamedTextColor.GOLD))
        }
        val chosen = async(start = CoroutineStart.UNDISPATCHED) { surface.choose(bedrock, question) }
        assertEquals(listOf("Spawn", "§6Mine"), (forms.sent.single() as ChoiceForm).options)
        forms.answer?.invoke(1)
        assertEquals(Answer.Given(1), chosen.await())
        val forged = async(start = CoroutineStart.UNDISPATCHED) { surface.choose(bedrock, question) }
        forms.answer?.invoke(7)
        assertEquals(Answer.Cancelled(Answer.Reason.CLOSED), forged.await())
    }

    @Test
    fun `a choice body is the form's content, rendered with the question's values`() = runTest {
        val question = choiceQuestion<String>("Shop") {
            values = mapOf("coins" to "<red>12")
            body = "You have <coins> coins."
            option("sword", "Sword")
        }
        val chosen = async(start = CoroutineStart.UNDISPATCHED) { surface.choose(bedrock, question) }
        assertEquals("You have <red>12 coins.", plain((forms.sent.single() as ChoiceForm).content))
        forms.answer?.invoke(0)
        chosen.await()
        assertEquals("", ChoiceForm("Warp", listOf("Spawn")).content, "a choice without a body shows no content")
    }

    @Test
    fun `a Floodgate missing at the first question is looked up again after the retry interval and then kept`() {
        var clock = 0L
        var lookups = 0
        var installed = false
        val late = BedrockFormSurface(
            bedrock = {
                lookups++
                if (installed) BedrockFormSurface.Bedrock(players, forms) else null
            },
            text = Text.DEFAULT,
            now = { clock },
            retryNanos = 100,
        )
        assertFalse(late.canAsk(confirmQuestion("Sure?")))
        installed = true
        clock = 99
        assertFalse(late.canAsk(confirmQuestion("Sure?")), "a miss is remembered within the interval")
        assertFalse(late.asksWithForms(bedrock))
        assertEquals(1, lookups)
        clock = 100
        assertTrue(late.canAsk(confirmQuestion("Sure?")))
        assertTrue(late.asksWithForms(bedrock))
        assertFalse(late.asksWithForms(java))
        installed = false
        clock = 10_000
        assertTrue(late.canAsk(confirmQuestion("Sure?")), "a find is kept")
        assertEquals(2, lookups)
    }

    @Test
    fun `a closed surface asks no one with forms`() {
        assertTrue(surface.asksWithForms(bedrock))
        surface.shutDown()
        assertFalse(surface.asksWithForms(bedrock))
    }

    @Test
    fun `leaving, a newer form, a refused send and the runtime closing each end the ask once`() = runTest {
        val left = async(start = CoroutineStart.UNDISPATCHED) { surface.confirm(bedrock, confirmQuestion("A?")) }
        surface.left(bedrockId)
        assertEquals(Answer.Cancelled(Answer.Reason.LEFT), left.await())

        val replaced = async(start = CoroutineStart.UNDISPATCHED) { surface.confirm(bedrock, confirmQuestion("B?")) }
        val newer = async(start = CoroutineStart.UNDISPATCHED) { surface.confirm(bedrock, confirmQuestion("C?")) }
        assertEquals(Answer.Cancelled(Answer.Reason.REPLACED), replaced.await())

        surface.shutDown()
        assertEquals(Answer.Cancelled(Answer.Reason.SHUT_DOWN), newer.await())
        assertFalse(surface.canAsk(confirmQuestion("D?")))

        val fresh = BedrockFormSurface({ BedrockFormSurface.Bedrock(players, forms) }, Text.DEFAULT)
        forms.refuse = true
        assertEquals(Answer.Cancelled(Answer.Reason.UNSUPPORTED), fresh.confirm(bedrock, confirmQuestion("E?")))
    }

    @Test
    fun `an ask the runtime closes under before its form is sent ends as shut down and sends nothing`() = runTest {
        var lookups = 0
        // The first lookup finds the player's forms; the second is made by the ask itself, past every earlier check.
        val closing = player { if (++lookups == 2) surface.shutDown() }
        val answer = withTimeoutOrNull(1_000) { surface.confirm(closing, confirmQuestion("Sure?")) }
        assertEquals(Answer.Cancelled(Answer.Reason.SHUT_DOWN), answer)
        assertEquals(2, lookups)
        assertTrue(forms.sent.isEmpty())
    }

    @Test
    fun `a form that fails to send leaves no ask behind`() = runTest {
        forms.failure = IllegalStateException("Geyser is gone")
        val failure = runCatching { surface.confirm(bedrock, confirmQuestion("Sure?")) }.exceptionOrNull()
        assertEquals("Geyser is gone", failure?.message)
        val asking = BedrockFormSurface::class.java.getDeclaredField("asking").apply { isAccessible = true }
        assertEquals(emptyMap<UUID, Any>(), asking.get(surface))
    }

    @Test
    fun `cancelling the caller closes the form on the client and a late answer is ignored`() = runTest {
        val asked = async(start = CoroutineStart.UNDISPATCHED) { surface.confirm(bedrock, confirmQuestion("Sure?")) }
        asked.cancel()
        yield()
        assertEquals(listOf(bedrockId), forms.closed)
        forms.answer?.invoke(true)
        assertTrue(asked.isCancelled)
    }

    @Test
    fun `the Cumulus text form puts the problem above the field and reads the field`() {
        var typed: String? = "unset"
        val form = CumulusForms.text(TextForm("Title", "§cToo short", "Name", "ab")) { typed = it }
        assertEquals("Title", form.title())
        val (problem, field) = form.content()
        assertEquals("§cToo short", (problem as LabelComponent).text())
        assertEquals("ab", (field as InputComponent).defaultText())
        respond(form, """[null,"Sculkton"]""")
        assertEquals("Sculkton", typed)
        respond(form, "null")
        assertNull(typed)
    }

    @Test
    fun `the Cumulus confirm and choice forms answer the button pressed`() {
        var confirmed: Boolean? = null
        val modal = CumulusForms.confirm(ConfirmForm("Sure?", "It cannot be undone", "Yes", "No")) { confirmed = it }
        assertEquals(
            listOf("Sure?", "It cannot be undone", "Yes", "No"),
            listOf(modal.title(), modal.content(), modal.button1(), modal.button2()),
        )
        respond(modal, "true")
        assertEquals(true, confirmed)
        respond(modal, "false")
        assertEquals(false, confirmed)

        var chosen: Int? = -1
        val simple = CumulusForms.choose(ChoiceForm("Warp", listOf("Spawn", "Mine"))) { chosen = it }
        assertEquals(listOf("Spawn", "Mine"), simple.buttons().map { it?.text() })
        respond(simple, "1")
        assertEquals(1, chosen)
        chosen = -1
        respond(simple, "9")
        assertTrue(chosen == null || chosen == -1, "a button the form never had is never answered: $chosen")
        assertEquals("Pick one", CumulusForms.choose(ChoiceForm("Warp", listOf("Spawn"), "Pick one")) {}.content())
    }

    // What Floodgate does with the client's response: the form's own definition parses it and runs its handlers.
    private fun <F : Form> respond(form: F, json: String) {
        FormDefinitions.instance().definitionFor<FormDefinition<F, *, *>, F>(form).handleFormResponse(form, json)
    }

    private fun plain(legacy: String): String = legacy.replace(Regex("§."), "")

    private fun player(id: UUID): Player = player(id) {}

    private fun player(onLookup: () -> Unit): Player = player(bedrockId, onLookup)

    private fun player(id: UUID, onLookup: () -> Unit): Player =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            if (method.name == "getUniqueId") id.also { onLookup() } else null
        } as Player
}
