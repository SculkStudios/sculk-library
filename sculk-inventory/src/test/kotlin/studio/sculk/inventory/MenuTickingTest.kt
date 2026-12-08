@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.inventory.testing.FakeMenu
import studio.sculk.item.item
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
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
        menus.open(steve.player, wallet, 0)
        menus.open(alex.player, plain, 0)
        server.tick()
        built.clear()
        coins = 6
        balance.invalidate()
        server.tick()
        assertEquals(listOf("<shop_coins> coins"), built, "only the menu showing the coins rebuilt")
    }
}
