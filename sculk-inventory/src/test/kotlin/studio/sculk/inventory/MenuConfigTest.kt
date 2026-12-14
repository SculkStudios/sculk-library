@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.serialization.Serializable
import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.inventory.testing.FakeMenu
import studio.sculk.item.item
import java.lang.reflect.Proxy
import java.nio.file.Path
import kotlin.io.path.writeText

class MenuConfigTest {
    @Serializable
    data class Settings(val shop: MenuConfig = MenuConfig())

    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        if (method.name == "getName") "Steve" else null
    } as Player

    private val yaml = """
        shop:
          title: "<primary>Shop <coins>"
          rows: 3
          pattern:
            - "# # # # # # # # #"
            - "# . . b . s . . #"
            - "# # # # # # # # #"
          items:
            "#": { material: gray_stained_glass_pane, hide-tooltip: true }
            b: { material: emerald, name: "<success>Buy", lore: ["<muted>One coin"], action: buy }
            s: { material: "minecraft:gold_ingot", name: "<warning>Sell", action: sell }
    """.trimIndent()

    // Unit tests have no registry, so every material counts as an item and every spec as valid.
    private fun <S : Any> bind(config: MenuConfig, build: ConfigMenuBuilder<S>.() -> Unit) =
        menuFrom(config, { true }, { SculkResult.success(it) }, build)

    private fun load(dir: Path, text: String = yaml): MenuConfig {
        val file = dir.resolve("menus.yml")
        file.writeText(text)
        return SculkConfig.load<Settings>(file).getOrThrow().value.shop
    }

    @Test
    fun `a menu read from a config file shows its items and runs the actions code bound`(@TempDir dir: Path) {
        val shop = bind<Int>(load(dir)) {
            title { coins -> mapOf("coins" to coins) }
            action("buy") { update { it - 1 } }
            action("sell") { update { it + 1 } }
        }.getOrThrow()
        val fake = FakeMenu(shop, 10, player)
        assertEquals("<primary>Shop <coins>", fake.title)
        assertEquals(mapOf("coins" to 10), fake.titleValues)
        assertEquals(Material.EMERALD, fake.items.getValue(12).type)
        assertEquals(listOf("<muted>One coin"), fake.items.getValue(12).lore)
        assertEquals(Material.GOLD_INGOT, fake.items.getValue(14).type)
        assertEquals(Material.GRAY_STAINED_GLASS_PANE, fake.items.getValue(0).type)
        assertTrue(10 !in fake.items)
        fake.click(12)
        fake.click(12)
        fake.click(14)
        assertEquals(9, fake.state)
        assertEquals(listOf(12, 14), fake.buttons)
    }

    @Test
    fun `code can draw over the configured items from the state`(@TempDir dir: Path) {
        val shop = bind<Int>(load(dir)) {
            action("buy") {}
            action("sell") {}
            menu { render { coins -> if (coins == 0) slot(slots.marked('b'), item(Material.BARRIER)) } }
        }.getOrThrow()
        assertEquals(Material.BARRIER, FakeMenu(shop, 0, player).items.getValue(12).type)
        assertEquals(Material.EMERALD, FakeMenu(shop, 5, player).items.getValue(12).type)
    }

    @Test
    fun `a config naming an action the plugin lacks is refused with what to fix`(@TempDir dir: Path) {
        val refused = bind<Int>(load(dir)) { action("buy") {} }
        val failure = refused as SculkFailure.InvalidInput
        assertEquals("menu config items.s.action", failure.location)
        assertEquals("sell", failure.received)
    }

    @Test
    fun `mistakes an operator can make are failures, not exceptions`() {
        fun failure(config: MenuConfig): String = (bind<Int>(config) {} as SculkFailure.InvalidInput).location
        assertEquals("menu config rows", failure(MenuConfig(rows = 7)))
        assertEquals("menu config type", failure(MenuConfig(type = "barrel")))
        assertEquals("menu config pattern", failure(MenuConfig(rows = 1, pattern = listOf("# #"))))
        val row = listOf("#########")
        assertEquals("menu config items", failure(MenuConfig(rows = 1, pattern = row, items = mapOf("##" to MenuItemConfig()))))
        assertEquals("menu config items.x", failure(MenuConfig(rows = 1, pattern = row, items = mapOf("x" to MenuItemConfig()))))
        assertEquals(
            "menu config items.#.material",
            failure(MenuConfig(rows = 1, pattern = row, items = mapOf("#" to MenuItemConfig(material = "not_a_thing")))),
        )
        assertEquals(
            "menu config items.#.model",
            failure(MenuConfig(rows = 1, pattern = row, items = mapOf("#" to MenuItemConfig(model = "Bad Key")))),
        )
        assertEquals(
            "menu config items.#",
            failure(MenuConfig(rows = 1, pattern = row, items = mapOf("#" to MenuItemConfig(amount = 500)))),
        )
    }

    @Test
    fun `an item outside a menu config is refused for the same mistakes, named as a menu item`() {
        fun failure(item: MenuItemConfig): String = (item.toSpec() as SculkFailure.InvalidInput).location
        assertEquals("menu item.material", failure(MenuItemConfig(material = "not_a_thing")))
        assertEquals("menu item.material", failure(MenuItemConfig(material = "air")))
    }
}
