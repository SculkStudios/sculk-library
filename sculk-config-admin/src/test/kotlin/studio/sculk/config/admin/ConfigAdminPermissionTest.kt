@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import kotlinx.coroutines.test.runTest
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigEdit
import studio.sculk.config.ConfigField
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuItemConfig
import studio.sculk.item.item
import studio.sculk.permission.PermissionCheck
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

/** Who may save through the editor, asked again at every save, and what the editable filter keeps out. */
class ConfigAdminPermissionTest {
    @TempDir
    lateinit var directory: Path

    private var granted = true

    // Answers only what a permission check asks; anything else is a test bug.
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "hasPermission" -> granted && args?.first() == NODE
            "isPermissionSet" -> granted && args?.first() == NODE
            "isOp" -> false
            else -> error("the check must not call Player.${method.name}")
        }
    } as Player

    @Test
    fun `staff who lose the permission while the editor is open may no longer save`() {
        val check = PermissionCheck.node(NODE)
        assertTrue(mayEdit(player, check), "allowed when the editor opened")
        granted = false
        assertFalse(mayEdit(player, check), "refused at the next save")
        assertTrue(mayEdit(player, null), "an editor without a permission leaves it to the caller")
    }

    @Test
    fun `a setting the editable filter refuses is never shown, so no click can edit it`() = runTest {
        val config = SculkConfig.load<ShopSettings>(directory.resolve("shop.yml")).getOrThrow()
        val editor = EditorHarness(config, backgroundScope, editable = { it.path != "slots" })
        val shown = editor.menu.items.values.mapNotNull { it.values["path"] }
        assertFalse("slots" in shown, shown.toString())
        assertTrue("open" in shown, shown.toString())
    }

    @Test
    fun `an empty list is kept out when the filter refuses everything a new entry would hold`() = runTest {
        val config = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()
        val refused = EditorHarness(config, backgroundScope, editable = { !it.path.startsWith("tiers") })
        assertEquals(listOf("wheel", "sites", "broadcast"), refused.shown())
        val partly = EditorHarness(config, backgroundScope, editable = { !it.path.endsWith(".votes") })
        assertTrue("tiers" in partly.shown(), "a new tier still has a name to set")
    }

    @Test
    fun `an entry shows neither a refused setting's value nor a refused entry`() = runTest {
        val config = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()
        val editor = EditorHarness(config, backgroundScope, editable = { !it.path.endsWith(".weight") && !it.path.startsWith("wheel[1]") })
        editor.menu.click(editor.slotOf("wheel"))
        assertEquals(listOf("wheel[0]", "wheel[2]"), editor.shown())
        assertFalse(editor.lore("wheel[0]").any { "weight" in it }, editor.lore("wheel[0]").toString())
    }

    @Test
    fun `a plugin's look is not asked about an entry or section holding a setting the filter keeps out`() = runTest {
        directory.resolve("rewards.yml").writeText("wheel:\n  - name: diamonds\n    weight: 7\n    icon: { material: gold, amount: 3 }\n")
        val config = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()
        val hooks = EntryLooks {
            look(Prize.serializer()) { EntryLook(item(Material.DIAMOND) { name = "weighs ${it.weight}" }, listOf("weighs ${it.weight}")) }
            look(PrizeIcon.serializer()) { EntryLook(item(Material.EMERALD) { name = "x${it.amount}" }, listOf("x${it.amount}")) }
        }
        val filter = { field: ConfigField -> !field.path.endsWith(".weight") && !field.path.endsWith(".amount") }
        val sections = mapOf("wheel[0].icon" to MenuItemConfig(material = "item_frame"))
        listOf(ConfigAdminMenuConfig(), ConfigAdminMenuConfig(sections = sections)).forEach { look ->
            val editor = EditorHarness(config, backgroundScope, look, editable = filter, hooks = hooks)
            editor.menu.click(editor.slotOf("wheel"))
            val prize = editor.menu.items.getValue(editor.slotOf("wheel[0]"))
            assertEquals(Material.PAPER to "<primary><setting>", prize.type to prize.name)
            assertTrue("name: diamonds" in editor.lore("wheel[0]"), editor.lore("wheel[0]").toString())
            assertFalse(editor.lore("wheel[0]").any { "7" in it }, editor.lore("wheel[0]").toString())
            editor.menu.click(editor.slotOf("wheel[0]"))
            val icon = editor.menu.items.getValue(editor.slotOf("wheel[0].icon"))
            assertEquals(if (look.sections.isEmpty()) Material.CHEST else Material.ITEM_FRAME, icon.type)
            assertEquals("1 setting(s)", editor.lore("wheel[0].icon").first())
            assertFalse(editor.lore("wheel[0].icon").any { "x3" in it }, editor.lore("wheel[0].icon").toString())
        }
    }

    @Test
    fun `a problem with a setting the filter keeps out is told without its name or value`() = runTest {
        val config = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()
        val editor = EditorHarness(config, backgroundScope, editable = { !it.path.endsWith("].name") })
        editor.menu.click(editor.slotOf("tiers"))
        editor.menu.click(ADD)
        repeat(2) { editor.menu.click(BACK) }
        val save = EditorHarness.render(editor.menu.items.getValue(SAVE))
        assertEquals("A setting this editor leaves out needs a fix in the file.", save.last())
        assertTrue("A setting this editor leaves out needs a fix in the file." in editor.lore("tiers"), editor.lore("tiers").toString())
        editor.menu.click(SAVE)
        assertEquals("Not saved: A setting this editor leaves out needs a fix in the file.", editor.messages.last())
    }

    @Test
    fun `no change to a list carries an entry the filter keeps out to a place it shows`() = runTest {
        val config = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()
        val editor = EditorHarness(config, backgroundScope, editable = { !it.path.startsWith("wheel[1]") })
        editor.menu.click(editor.slotOf("wheel"))
        editor.menu.click(editor.slotOf("wheel[0]"), ClickType.SHIFT_LEFT)
        repeat(2) { editor.menu.click(editor.slotOf("wheel[0]"), ClickType.DROP) }
        editor.menu.click(ARRANGE)
        editor.menu.click(editor.slotOf("wheel[0]"))
        editor.menu.click(editor.slotOf("wheel[2]"), ClickType.RIGHT)
        assertEquals(4, editor.messages.size, editor.messages.toString())
        assertTrue(editor.messages.all { "keeps out" in it }, editor.messages.toString())
        assertEquals(listOf("wheel[0]", "wheel[2]"), editor.shown())
        assertEquals(0, editor.session.unsaved)
    }

    @Test
    fun `an item never changes a setting the filter keeps out`() = runTest {
        val config = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()
        config.update(listOf(ConfigEdit.Insert("wheel[0].icon"))).getOrThrow()
        val amount = PrizeIcon().amount
        val hooks = EntryLooks {
            fromItem(PrizeIcon.serializer()) { stack -> PrizeIcon(stack.type.name.lowercase(), stack.amount) }
            fromItem(Prize.serializer()) { stack -> Prize(stack.type.name.lowercase(), stack.amount) }
        }
        val hidden = { path: String -> path.endsWith(".amount") || path.endsWith(".weight") }
        val editor = EditorHarness(config, backgroundScope, editable = { !hidden(it.path) }, hooks = hooks)
        editor.menu.click(editor.slotOf("wheel"))
        editor.cursor = TestStack(Material.DIAMOND, amount + 1)
        editor.menu.click(ADD)
        editor.menu.click(BACK)
        editor.cursor = null
        editor.menu.click(editor.slotOf("wheel[0]"))
        // One icon is there already and the other is not set yet; neither takes the amount of the stack.
        for (entry in listOf("wheel[0]", "wheel[1]")) {
            editor.menu.click(BACK)
            editor.menu.click(editor.slotOf(entry))
            editor.cursor = TestStack(Material.DIAMOND, amount + 1)
            editor.menu.click(editor.slotOf("$entry.icon"))
            assertTrue("keeps out" in editor.messages.last(), editor.messages.toString())
            editor.cursor = TestStack(Material.EMERALD, amount)
            editor.menu.click(editor.slotOf("$entry.icon"))
            editor.cursor = null
        }
        assertEquals(2, editor.messages.size, editor.messages.toString())
        editor.menu.click(SAVE)
        assertEquals(List(2) { PrizeIcon("emerald", amount) }, config.value.wheel.take(2).map { it.icon })
        assertEquals(Prize(), config.value.wheel.last(), "a new entry starts from its defaults instead")
    }

    @Test
    fun `entries move freely when the filter keeps the same setting of each one out`() = runTest {
        val config = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()
        val editor = EditorHarness(config, backgroundScope, editable = { !it.path.endsWith(".weight") })
        editor.menu.click(editor.slotOf("wheel"))
        editor.menu.click(ARRANGE)
        editor.menu.click(editor.slotOf("wheel[0]"))
        assertEquals(emptyList<String>(), editor.messages)
        assertEquals(1, editor.session.unsaved)
    }

    @Test
    fun `a long list is shown through the filter without reading every setting for each entry`() = runTest {
        val config = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()
        config.save(config.value.copy(broadcast = List(5_000) { line -> "line $line" })).getOrThrow()
        val editor = EditorHarness(config, backgroundScope)
        assertTimeoutPreemptively(Duration.ofSeconds(20)) { editor.menu.click(editor.slotOf("broadcast")) }
        assertEquals("broadcast[0]", editor.shown().first())
    }

    private companion object {
        const val BACK = 45
        const val ADD = 47
        const val SAVE = 49
        const val ARRANGE = 51
        const val NODE = "shop.admin.config"
    }
}
