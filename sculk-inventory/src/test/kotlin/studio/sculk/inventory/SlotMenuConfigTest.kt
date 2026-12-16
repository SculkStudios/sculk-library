@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.serialization.Serializable
import org.bukkit.Material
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
import studio.sculk.item.CustomModel
import studio.sculk.item.ItemRef
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.testkit.paper.FakePlayer
import java.nio.file.Path
import kotlin.io.path.writeText

/** Configured items and slot menus, made without a server: every material counts as an item and every spec as valid. */
class SlotMenuConfigTest {
    @Serializable
    data class Settings(val vote: SlotMenuConfig = SlotMenuConfig())

    private val steve = FakePlayer("Steve")
    private val reported = mutableListOf<String>()
    private val marker = item(Material.BARRIER) { name = "<danger>Missing <item>" }
    private val broken = BrokenItems(marker) { reported += it }

    private fun make(config: MenuItemConfig, where: String, custom: ((ItemRef) -> SculkResult<ItemSpec>)? = null) =
        when (val made = spec(where, config, { true }, { SculkResult.success(it) }, custom)) {
            is SculkResult.Success -> made.value
            is SculkFailure -> broken.mark(where, config.material, made)
        }

    private fun load(dir: Path, text: String): SlotMenuConfig {
        val file = dir.resolve("menus.yml")
        file.writeText(text)
        return SculkConfig.load<Settings>(file).getOrThrow().value.vote
    }

    @Test
    fun `legacy ampersand codes in names and lore become tags, beside the tags written with them`() {
        val made = make(MenuItemConfig(material = "paper", name = "&cHot <bold>deal", lore = listOf("&7Plain", "<muted>As is")), "here")
        assertTrue(made.name.orEmpty().startsWith("<red>Hot <bold>deal"), made.name)
        assertTrue(made.lore.first().startsWith("<gray>Plain"), "${made.lore}")
        assertEquals("<muted>As is", made.lore[1])
    }

    @Test
    fun `a head and a model number dress a player head`() {
        val made = make(MenuItemConfig(material = "player_head", head = "Notch", customModelData = 1001, hideVanillaLines = true), "here")
        assertTrue(made.hideVanillaLines)
        assertEquals("Notch", made.profile?.name)
        assertEquals(CustomModel(floats = listOf(1001f)), made.customModel)
    }

    @Test
    fun `a head on anything but a player head is refused as the operator's mistake`() {
        val made = spec("here", MenuItemConfig(material = "stone", head = "Notch"), { true }, { SculkResult.success(it) })
        assertTrue(made is SculkFailure.InvalidInput, "$made")
    }

    @Test
    fun `a custom item id resolves through the custom items given and is dressed in the configured name`() {
        val ruby = item(Material.RED_DYE) { name = "Ruby" }
        val made = make(MenuItemConfig(material = "nexo:ruby", name = "<primary>Shop ruby"), "here") { ref ->
            assertEquals("nexo:ruby", ref.toString())
            SculkResult.success(ruby)
        }
        assertEquals(Material.RED_DYE, made.type)
        assertEquals("<primary>Shop ruby", made.name)
    }

    @Test
    fun `an item that cannot be made shows the marker and is reported once however often it is drawn`() {
        val missing = MenuItemConfig(material = "nexo:gone")
        val first = make(missing, "buttons.shop.item") { SculkFailure.InvalidInput("custom item", "a defined item", "nexo:gone") }
        make(missing, "buttons.shop.item") { SculkFailure.InvalidInput("custom item", "a defined item", "nexo:gone") }
        assertEquals(Material.BARRIER, first.type)
        assertEquals(1, reported.size, "$reported")
        assertTrue(reported.single().contains("buttons.shop.item"))
        broken.forget()
        make(missing, "buttons.shop.item") { SculkFailure.InvalidInput("custom item", "a defined item", "nexo:gone") }
        assertEquals(2, reported.size, "a reload reports a problem still there again")
    }

    @Test
    fun `a custom item id without custom items is refused with the way to resolve it`() {
        val made = spec("here", MenuItemConfig(material = "nexo:ruby"), { true }, { SculkResult.success(it) })
        assertTrue((made as SculkFailure.InvalidInput).describe().contains("CustomItems"), made.describe())
    }

    private val yaml = """
        vote:
          title: "<primary>Vote <player>"
          rows: 3
          buttons:
            wheel:
              slot: 13
              item: { material: nether_star, name: "Spins: <spins>" }
              inactive-item: { material: gray_dye, name: "No spins" }
              sound: { sound: ui.button.click, volume: 0.5, pitch: 1.2 }
            close: { slot: 22, item: { material: barrier } }
            shop: { slot: 11, enabled: false, item: { material: emerald } }
    """.trimIndent()

    private fun bind(config: SlotMenuConfig, clicked: MutableList<String> = mutableListOf()) = menuFrom<Int>(config, {
        title { mapOf("player" to "Steve") }
        button("wheel", active = { it > 0 }, values = { mapOf("spins" to it) }) {
            clicked += "wheel"
            update { it - 1 }
        }
        button("close") { clicked += "close" }
        button("shop") { clicked += "shop" }
    }) { item, where -> make(item, where) }

    @Test
    fun `a slot menu shows each enabled button where the file puts it, quieter while it cannot act`(@TempDir dir: Path) {
        val vote = bind(load(dir, yaml)).getOrThrow()
        val fake = FakeMenu(vote, 2, steve.player)
        assertEquals(listOf(13, 22), fake.buttons, "the disabled shop button is left out")
        assertEquals(Material.NETHER_STAR, fake.items.getValue(13).type)
        assertEquals(mapOf("spins" to "2"), fake.items.getValue(13).values)
        fake.click(13)
        fake.click(13)
        assertEquals(Material.GRAY_DYE, fake.items.getValue(13).type, "no spins left shows the inactive item")
    }

    @Test
    fun `a click plays the button's configured sound before its handler runs`(@TempDir dir: Path) {
        val fake = FakeMenu(bind(load(dir, yaml)).getOrThrow(), 1, steve.player)
        fake.click(13)
        assertEquals(listOf("ui.button.click"), steve.sounds.map { it.name().asString().removePrefix("minecraft:") })
        assertEquals(0.5f, steve.sounds.single().volume())
    }

    @Test
    fun `a slot menu refuses buttons the code does not bind, slots outside the chest and shared slots`(@TempDir dir: Path) {
        val unknown = load(dir, "vote:\n  buttons:\n    spin: { slot: 1 }")
        assertTrue((bind(unknown) as SculkFailure.InvalidInput).describe().contains("buttons.spin"))
        val outside = load(dir, "vote:\n  rows: 1\n  buttons:\n    close: { slot: 9 }")
        assertTrue((bind(outside) as SculkFailure.InvalidInput).describe().contains("buttons.close.slot"))
        val shared = load(dir, "vote:\n  buttons:\n    close: { slot: 4 }\n    wheel: { slot: 4 }")
        assertTrue(bind(shared) is SculkFailure.InvalidInput)
        val silent = load(dir, "vote:\n  buttons:\n    close: { slot: 4, sound: { sound: 'not a key' } }")
        assertTrue((bind(silent) as SculkFailure.InvalidInput).describe().contains("sound"))
    }
}
