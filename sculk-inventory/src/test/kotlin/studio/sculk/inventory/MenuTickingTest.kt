@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.inventory.testing.FakeMenu
import studio.sculk.item.item
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.text.toPlainText
import java.lang.reflect.Proxy

/** Menus that draw again as ticks pass, and as the placeholders they show change. */
class MenuTickingTest {
    private val server = FakeServer.start()
    private val scope = server.scope("menu-ticking")
    private val built = mutableListOf<String>()

    // Renders each item's name through the resolver, as a server would, and records which names were built.
    private val menus = Menus(server.plugin, server.tasks, scope).apply {
        icon = { spec, text, resolver ->
            text.render(spec.name.orEmpty(), resolver)
            built += spec.name.orEmpty()
            null
        }
    }
    private val steve = server.player("Steve")

    @AfterEach
    fun stop() {
        if (!scope.isClosed) scope.close()
        server.tick()
        server.close()
    }

    private val frames = listOf(item(Material.RED_WOOL), item(Material.GREEN_WOOL), item(Material.BLUE_WOOL))

    private val spinner = menu<Int>(MenuLayout.chest(1)) {
        tickEvery(5)
        render { animate(0, frames, everyTicks = 10) }
    }

    @Test
    fun `animated frames follow the ticks a ticking menu has seen`() {
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, _, _ -> null } as Player
        val fake = FakeMenu(spinner, 0, player)
        assertEquals(Material.RED_WOOL, fake.items.getValue(0).type)
        fake.tick(9)
        assertEquals(Material.RED_WOOL, fake.items.getValue(0).type)
        fake.tick(1)
        assertEquals(Material.GREEN_WOOL, fake.items.getValue(0).type)
        fake.tick(20)
        assertEquals(Material.RED_WOOL, fake.items.getValue(0).type, "the frames loop")
        assertEquals(30, fake.ticks)
    }

    @Test
    fun `a menu refuses intervals it cannot keep and animations without frames`() {
        assertThrows<IllegalArgumentException> { menu<Int>(MenuLayout.chest(1)) { tickEvery(0) } }
        val broken = menu<Int>(MenuLayout.chest(1)) { render { animate(0, emptyList()) } }
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, _, _ -> null } as Player
        assertThrows<IllegalArgumentException> { FakeMenu(broken, 0, player) }
    }

    @Test
    fun `a title that shows a placeholder reopens once with its new value, and only when that changed`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        var coins = 5
        val balance = registry.global("shop:coins", refresh = Refresh.UntilInvalidated) { coins }
        menus.show(steve.player, wallet(registry), 0)
        server.tick()
        val first = steve.menu

        balance.invalidate()
        repeat(2) { server.tick() }
        assertSame(first, steve.menu)

        coins = 6
        balance.invalidate()
        repeat(2) { server.tick() }
        assertNotSame(first, steve.menu)
        assertEquals("Coins 6", server.inventories.last().title?.toPlainText())
    }

    @Test
    fun `a placeholder that changes while the first window is being made is shown in its title`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        var coins = 5
        val balance = registry.global("shop:coins", refresh = Refresh.UntilInvalidated) { coins }
        menus.icon = { _, _, _ ->
            if (coins == 5) {
                coins = 6
                balance.invalidate()
            }
            null
        }
        menus.show(steve.player, wallet(registry), 0)
        server.tick()
        assertEquals("Coins 6", server.inventories.last().title?.toPlainText())
    }

    @Test
    fun `placeholders that keep changing a title swap the window again only after a rest`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        var coins = 5
        val balance = registry.global("shop:coins", refresh = Refresh.UntilInvalidated) { coins }
        val session = menus.show(steve.player, wallet(registry), 0)
        server.tickOnce()

        fun earn() {
            coins++
            balance.invalidate()
        }
        earn()
        server.tickOnce()
        assertEquals("Coins 6", server.inventories.last().title?.toPlainText())

        // The rest has begun: its end is the one task left, and only then is the title looked at again.
        earn()
        assertEquals(1, server.pending)
        assertEquals("Coins 6", server.inventories.last().title?.toPlainText())
        repeat(2) { server.tickOnce() }
        assertEquals("Coins 7", server.inventories.last().title?.toPlainText())
        assertTrue(session.isOpen)
        assertEquals(3, server.inventories.size)
    }

    private fun wallet(registry: PlaceholderRegistry) = menu<Int>(MenuLayout.chest(1)) {
        placeholders(registry)
        title("Coins <shop_coins>")
        render { slot(0, item(Material.GOLD_INGOT)) }
    }

    @Test
    fun `a registry is listened to only while a menu that watches it is open, and only for what that menu shows`() {
        fun wallet(registry: PlaceholderRegistry) = menu<Int>(MenuLayout.chest(1)) {
            placeholders(registry)
            render { page -> slot(0, item(Material.GOLD_INGOT) { name = if (page == 0) "<shop_coins> coins" else "page $page" }) }
        }
        val registries = List(2) { PlaceholderRegistry(server.scope("placeholders-$it")) }
        val coins = registries.map { it.global("shop:coins", refresh = Refresh.UntilInvalidated) { 5 } }
        menus.show(steve.player, wallet(registries[0]), 0)
        server.tick()
        val session = menus.show(steve.player, wallet(registries[1]), 0)
        server.tick()
        assertEquals(1, menus.watchedRegistries)

        built.clear()
        coins[0].invalidate()
        server.tick()
        assertEquals(emptyList<String>(), built)

        session.update { 1 }
        built.clear()
        coins[1].invalidate()
        server.tick()
        assertEquals(emptyList<String>(), built)

        steve.player.closeInventory()
        assertEquals(0, menus.watchedRegistries)
    }

    @Test
    fun `a placeholder change rebuilds only the menus that show it`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        var coins = 5
        val balance = registry.global("shop:coins", refresh = Refresh.UntilInvalidated) { coins }
        registry.global("server:motd", refresh = Refresh.UntilInvalidated) { "hello" }
        val wallet = menu<Int>(MenuLayout.chest(1)) {
            placeholders(registry)
            render { slot(0, item(Material.GOLD_INGOT) { name = "<shop_coins> coins" }) }
        }
        val plain = menu<Int>(MenuLayout.chest(1)) {
            placeholders(registry)
            render { slot(0, item(Material.STONE) { name = "Stone" }) }
        }
        val alex = server.player("Alex")
        menus.show(steve.player, wallet, 0)
        menus.show(alex.player, plain, 0)
        server.tick()
        built.clear()
        coins = 6
        balance.invalidate()
        server.tick()
        assertEquals(listOf("<shop_coins> coins"), built, "only the menu showing the coins rebuilt")
    }

    @Test
    fun `a placeholder change rebuilds only the slots that show it, and refresh rebuilds them all`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        val balance = registry.global("shop:coins", refresh = Refresh.UntilInvalidated) { 5 }
        registry.global("shop:gems", refresh = Refresh.UntilInvalidated) { 1 }
        val shop = menu<Int>(MenuLayout.chest(6)) {
            placeholders(registry)
            render {
                slot(0, item(Material.GOLD_INGOT) { name = "<shop_coins> coins" })
                slot(1, item(Material.EMERALD) { name = "<shop_gems> gems" })
                (2 until 54).forEach { slot(it, item(Material.STONE) { name = "Pane $it" }) }
            }
        }
        val session = menus.show(steve.player, shop, 0)
        server.tick()
        assertEquals(54, built.size)

        built.clear()
        balance.invalidate()
        server.tick()
        assertEquals(listOf("<shop_coins> coins"), built)

        built.clear()
        session.refresh()
        assertEquals(54, built.size)
    }

    @Test
    fun `a placeholder change also draws what the render now reads differently, and follows a tag to its new slot`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        val balance = registry.global("shop:coins", refresh = Refresh.UntilInvalidated) { 5 }
        var place = 0
        val wallet = menu<Int>(MenuLayout.chest(1)) {
            placeholders(registry)
            render {
                slot(place, item(Material.GOLD_INGOT) { name = "<shop_coins> coins" })
                slot(8, item(Material.STONE) { name = "Moved $place" })
            }
        }
        menus.show(steve.player, wallet, 0)
        server.tick()

        built.clear()
        place = 3
        balance.invalidate()
        server.tick()
        assertEquals(setOf("<shop_coins> coins", "Moved 3"), built.toSet())

        built.clear()
        balance.invalidate()
        server.tick()
        assertEquals(listOf("<shop_coins> coins"), built)
    }

    @Test
    fun `a placeholder that changes while the menu is about to change size is shown also when it keeps its size`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        val values = mutableMapOf("shop:coins" to 1, "shop:gems" to 1)
        val (coins, gems) = values.keys.toList().map { key ->
            registry.global(key, refresh = Refresh.UntilInvalidated) { values.getValue(key) }
        }
        val shown = mutableMapOf<String, String>()
        menus.icon = { spec, text, resolver ->
            val name = spec.name.orEmpty()
            shown[name] = text.render(name, resolver).toPlainText()
            null
        }
        var tall = false
        val shop = menu<Int>(MenuLayout.chest(1)) {
            placeholders(registry)
            layout { MenuLayout.chest(if (tall) 2 else 1) }
            render {
                slot(0, item(Material.GOLD_INGOT) { name = "Coins <shop_coins>" })
                slot(1, item(Material.EMERALD) { name = "Gems <shop_gems>" })
            }
        }
        menus.show(steve.player, shop, 0)
        server.tick()
        val first = steve.menu

        fun change(value: Int, alsoGems: Boolean) {
            tall = true
            values["shop:coins"] = value
            coins.invalidate()
            tall = false
            if (alsoGems) {
                values["shop:gems"] = value
                gems.invalidate()
            }
            repeat(2) { server.tick() }
            assertSame(first, steve.menu)
        }
        change(2, alsoGems = true)
        assertEquals(setOf("Coins 2", "Gems 2"), shown.values.toSet(), "the next draw brings what was skipped")
        change(3, alsoGems = false)
        assertEquals(setOf("Coins 3", "Gems 2"), shown.values.toSet(), "and so does the reopen that is not needed after all")
    }

    @Test
    fun `a menu whose size was different for one draw alone keeps its buttons and shows what that draw was for`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        var coins = 1
        val balance = registry.global("shop:coins", refresh = Refresh.UntilInvalidated) { coins }
        val shown = mutableListOf<String>()
        menus.icon = { spec, text, resolver ->
            shown += text.render(spec.name.orEmpty(), resolver).toPlainText()
            null
        }
        var tallReads = 0
        var clicks = 0
        val shop = menu<Int>(MenuLayout.chest(1)) {
            placeholders(registry)
            layout { MenuLayout.chest(if (tallReads-- > 0) 2 else 1) }
            render { slot(0, item(Material.GOLD_INGOT) { name = "Coins <shop_coins>" }) { clicks++ } }
        }
        menus.show(steve.player, shop, 0)
        server.tick()
        val first = steve.menu

        coins = 2
        tallReads = 1
        balance.invalidate()
        repeat(2) { server.tick() }
        assertSame(first, steve.menu)
        assertEquals("Coins 2", shown.last())
        steve.click(0)
        assertEquals(1, clicks)
    }

    @Test
    fun `a placeholder only the title shows reopens the window, and one only an item shows leaves the title alone`() {
        val registry = PlaceholderRegistry(server.scope("placeholders"))
        var coins = 5
        var titles = 0
        val balance = registry.global("shop:coins", refresh = Refresh.UntilInvalidated) { coins }
        val gems = registry.global("shop:gems", refresh = Refresh.UntilInvalidated) { 1 }
        registry.global("shop:day", refresh = Refresh.UntilInvalidated) { "day ${++titles}" }
        val wallet = menu<Int>(MenuLayout.chest(1)) {
            placeholders(registry)
            title("Coins <shop_coins>")
            render {
                slot(0, item(Material.EMERALD) { name = "<shop_gems> gems" })
                slot(1, item(Material.STONE) { name = "Stone" })
            }
        }
        menus.show(steve.player, wallet, 0)
        server.tick()
        val first = steve.menu

        // The title's value is stale but nobody said so: a change of another placeholder does not look at it.
        coins = 6
        built.clear()
        gems.invalidate()
        repeat(2) { server.tick() }
        assertSame(first, steve.menu)
        assertEquals(listOf("<shop_gems> gems"), built)

        balance.invalidate()
        repeat(2) { server.tick() }
        assertEquals("Coins 6", server.inventories.last().title?.toPlainText())
    }
}
