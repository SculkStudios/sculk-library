@file:OptIn(SculkInternal::class)

package studio.sculk.prompt

import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkInternal
import studio.sculk.inventory.MenuForm
import studio.sculk.item.item
import studio.sculk.prompt.testing.FakePrompts
import studio.sculk.task.Answer
import java.lang.reflect.Proxy
import java.util.UUID

class BedrockPromptsTest {
    private fun player(id: UUID = UUID.randomUUID()): Player =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            if (method.name == "getUniqueId") id else null
        } as Player

    private class Surface(val forms: Set<UUID>) : PromptSurfaceAdapter {
        var asked: ChoiceQuestion<*>? = null

        override fun canAsk(question: PromptQuestion<*>): Boolean = true

        override fun asksWithForms(player: Player): Boolean = player.uniqueId in forms

        override suspend fun text(player: Player, question: TextQuestion): Answer<String> = Answer.Cancelled(Answer.Reason.UNSUPPORTED)

        override suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> =
            Answer.Cancelled(Answer.Reason.UNSUPPORTED)

        override suspend fun choose(player: Player, question: ChoiceQuestion<*>): Answer<Int> {
            asked = question
            return Answer.Given(0)
        }
    }

    @Test
    fun `a player is asked through forms only when a surface would ask them with one`() {
        val bedrock = player()
        val java = player()
        val prompts = PaperPrompts(listOf(Surface(emptySet()), Surface(setOf(bedrock.uniqueId))))
        assertTrue(prompts.usesBedrockForms(bedrock))
        assertFalse(prompts.usesBedrockForms(java))
        assertFalse(PaperPrompts(listOf(Surface(emptySet()))).usesBedrockForms(bedrock))
    }

    @Test
    fun `a choice carries its body to the surface that asks it`() = runTest {
        val surface = Surface(emptySet())
        val question = choiceQuestion<String>("Shop") {
            values = mapOf("coins" to 12)
            body = "You have <coins> coins."
            option("sword", "Sword")
        }
        assertEquals(Answer.Given("sword"), PaperPrompts(listOf(surface)).choose(player(), question))
        assertEquals("You have <coins> coins.", surface.asked?.body)
        assertNull(choiceQuestion<String>("Shop") { option("sword", "Sword") }.body)
    }

    @Test
    fun `the fake asks the players it is told are on Bedrock through forms`() {
        val bedrock = player()
        val prompts = FakePrompts(bedrock = listOf(bedrock.uniqueId))
        val java = player()
        assertTrue(prompts.usesBedrockForms(bedrock))
        assertFalse(prompts.usesBedrockForms(java))
        prompts.bedrock += java.uniqueId
        assertTrue(prompts.usesBedrockForms(java))
    }

    @Test
    fun `a menu step becomes a choice with the menu's title, body and buttons in order`() {
        val icons = listOf(item(Material.DIAMOND_SWORD), item(Material.BREAD))
        val labels = listOf(Component.text("Sword"), Component.text("Bread"))
        val form = MenuForm(Component.text("Shop"), Component.text("12 coins"), labels, icons)
        val question = form.toQuestion()
        assertEquals(Component.text("Shop"), question.values[question.title.removeSurrounding("<", ">")])
        assertEquals(Component.text("12 coins"), question.values[question.body?.removeSurrounding("<", ">")])
        assertEquals(listOf(0, 1), question.options.map { it.value })
        assertEquals(listOf(Component.text("Sword"), Component.text("Bread")), question.options.map { it.label })
        assertEquals(icons, question.options.map { it.icon })

        val bare = MenuForm(Component.text("Shop"), null, listOf(Component.text("Sword")), icons.take(1)).toQuestion()
        assertNull(bare.body)
    }
}
