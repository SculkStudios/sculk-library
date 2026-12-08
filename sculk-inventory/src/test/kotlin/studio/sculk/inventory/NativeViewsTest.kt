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
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item

/** Anvil prompts and trade menus driven through the real listeners by a [FakeServer]. */
class NativeViewsTest {
    private val server = FakeServer.start()
    private val scope = ResourceScope.root("views-test")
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
    @OptIn(SculkExperimental::class)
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
        views.show(steve.player, NativeViews.Open.Prompt(steve.player, anvil, prompt))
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
        views.show(steve.player, NativeViews.Open.Prompt(steve.player, steve.view(AnvilView::class.java, top), prompt))
        steve.quit()
        server.tick()
        assertEquals(listOf("cancel"), outcomes)
    }
}
