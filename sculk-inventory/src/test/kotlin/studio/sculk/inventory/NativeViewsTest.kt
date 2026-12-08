@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import io.papermc.paper.event.player.PlayerPurchaseEvent
import org.bukkit.Material
import org.bukkit.inventory.AnvilInventory
import org.bukkit.inventory.MerchantRecipe
import org.bukkit.inventory.view.AnvilView
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item
import studio.sculk.task.Answer
import studio.sculk.task.AnswerOnce

/** Anvil prompts and trade menus driven through the real listeners by a [FakeServer]. */
class NativeViewsTest {
    private val server = FakeServer.start()
    private val scope = server.scope("views-test")
    private val menus = Menus(server.plugin, server.tasks, scope)
    private val views = server.listenersOf<NativeViews>()
    private val steve = server.player("Steve")

    @AfterEach
    fun stop() {
        if (!scope.isClosed) scope.close()
        server.tick()
        server.close()
    }

    // A real offer needs an item, and an item the server's registries; the purchase only names the offer.
    private fun offer(): MerchantRecipe = MerchantRecipe::class.java.cast(
        sun.reflect.ReflectionFactory.getReflectionFactory()
            .newConstructorForSerialization(MerchantRecipe::class.java, Any::class.java.getDeclaredConstructor())
            .newInstance(),
    )

    private fun trading(menu: TradeMenu): List<MerchantRecipe> {
        val offers = menu.trades.map { offer() }
        val top = FakeServer.FakeInventory(null, 3).inventory
        views.show(steve.player, NativeViews.Open.Trading(steve.player, steve.view(top), menu, offers))
        return offers
    }

    private fun purchase(offer: MerchantRecipe): PlayerPurchaseEvent =
        server.fire(PlayerPurchaseEvent(steve.player, offer, false, true)) as PlayerPurchaseEvent

    @Test
    fun `a purchase is checked by the offer bought, not the offer selected, and an unknown offer is refused`() {
        val seen = mutableListOf<String>()
        val shop = tradeMenu("Shop") {
            trade(item(Material.COD), item(Material.EMERALD)) {
                seen += "cheap"
                true
            }
            trade(item(Material.DIAMOND), item(Material.EMERALD)) {
                seen += "guarded"
                false
            }
        }
        val offers = trading(shop)
        assertTrue(purchase(offers[1]).isCancelled)
        assertFalse(purchase(offers[0]).isCancelled)
        assertTrue(purchase(offer()).isCancelled)
        assertEquals(listOf("guarded", "cheap"), seen)
    }

    @Test
    fun `a completed trade is reported once with its offer, and a refused one never`() {
        val traded = mutableListOf<Trade>()
        val shop = tradeMenu("Shop") {
            trade(item(Material.COD), item(Material.EMERALD))
            trade(item(Material.DIAMOND), item(Material.EMERALD)) { false }
            onTraded { _, trade -> traded += trade }
        }
        val offers = trading(shop)
        purchase(offers[0])
        purchase(offers[1])
        assertEquals(listOf(shop.trades[0]), traded)
    }

    @Test
    fun `a prompt answered just before its player quits runs its answer and never its cancel`() {
        val outcomes = mutableListOf<String>()
        val prompt = textPrompt("Name") {
            onAnswer { _, text -> outcomes += "answer $text" }
            onCancel { outcomes += "cancel" }
        }
        val top = FakeServer.FakeInventory(null, 3, AnvilInventory::class.java).inventory
        val anvil = steve.view(AnvilView::class.java, top, mapOf("getRenameText" to "Daisy"))
        views.show(steve.player, NativeViews.Open.Prompt(steve.player, anvil, prompt, AnswerOnce()))
        assertTrue(steve.click(NativeViews.RESULT).isCancelled)
        steve.quit()
        server.tick()
        assertEquals(listOf("answer Daisy"), outcomes)
    }

    @Test
    fun `a prompt left by quitting is cancelled exactly once`() {
        val outcomes = mutableListOf<String>()
        val prompt = textPrompt("Name") {
            onAnswer { _, text -> outcomes += "answer $text" }
            onCancel { outcomes += "cancel" }
        }
        val top = FakeServer.FakeInventory(null, 3, AnvilInventory::class.java).inventory
        views.show(steve.player, NativeViews.Open.Prompt(steve.player, steve.view(AnvilView::class.java, top), prompt, AnswerOnce()))
        steve.quit()
        server.tick()
        assertEquals(listOf("cancel"), outcomes)
    }

    private fun asked(renamed: String? = null): AnswerOnce<String> {
        val asked = AnswerOnce<String>()
        val top = FakeServer.FakeInventory(null, 3, AnvilInventory::class.java).inventory
        val answers = renamed?.let { mapOf("getRenameText" to it) } ?: emptyMap()
        val anvil = steve.view(AnvilView::class.java, top, answers)
        views.show(steve.player, NativeViews.Open.Prompt(steve.player, anvil, textPrompt("Name") {}, asked))
        return asked
    }

    @Test
    fun `an asked prompt ends with the text the player took`() {
        val asked = asked(renamed = "Daisy")
        steve.click(NativeViews.RESULT)
        steve.click(NativeViews.RESULT)
        assertEquals(Answer.Given("Daisy"), asked.settled)
    }

    @Test
    fun `an asked prompt ends with why it was not answered`() {
        val closed = asked()
        steve.player.closeInventory()
        assertEquals(Answer.Cancelled(Answer.Reason.CLOSED), closed.settled)

        val replaced = asked()
        val replacing = asked()
        assertEquals(Answer.Cancelled(Answer.Reason.REPLACED), replaced.settled)

        scope.close()
        assertEquals(Answer.Cancelled(Answer.Reason.SHUT_DOWN), replacing.settled)
    }

    @Test
    fun `a plugin disabling, whose listeners no longer hear the close, empties the anvil so its icon is never handed back`() {
        val asked = asked()
        val anvil = steve.view.topInventory
        anvil.setItem(0, stack(Material.PAPER))
        server.disabling = true
        scope.close()
        server.tick()
        assertEquals(Answer.Cancelled(Answer.Reason.SHUT_DOWN), asked.settled)
        assertEquals(null, anvil.getItem(0))
        assertFalse(steve.view.topInventory is AnvilInventory, "the anvil is closed")
    }

    @Test
    fun `an asked prompt whose player leaves ends as left`() {
        val asked = asked()
        steve.quit()
        assertEquals(Answer.Cancelled(Answer.Reason.LEFT), asked.settled)
    }

    @Test
    fun `a caller that gives up closes the anvil it was asking with`() {
        val asked = asked()
        asked.cancel(Answer.Reason.CLOSED)
        views.dismiss(steve.player, asked)
        assertFalse(steve.view.topInventory is AnvilInventory, "the anvil is closed")
    }
}
