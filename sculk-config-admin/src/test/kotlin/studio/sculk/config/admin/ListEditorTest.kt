@file:OptIn(SculkExperimental::class, ExperimentalCoroutinesApi::class)

package studio.sculk.config.admin

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.bukkit.Material
import org.bukkit.event.inventory.ClickType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.Comment
import studio.sculk.config.ConfigEdit
import studio.sculk.config.ConfigFile
import studio.sculk.config.NotBlank
import studio.sculk.config.Range
import studio.sculk.config.SculkConfig
import studio.sculk.dialog.testing.FakeDialog
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuItemConfig
import studio.sculk.item.item
import java.nio.file.Path
import kotlin.io.path.writeText

@Serializable
enum class PrizeKind { COMMAND, MESSAGE, ITEM }

@Serializable
data class PrizeIcon(val material: String = "paper", @Range(min = 1, max = 64) val amount: Int = 1)

@Serializable
data class Prize(
    @Comment("What the wheel shows. Keep it short.")
    val name: String = "prize",
    @Range(min = 1, max = 1000)
    val weight: Int = 1,
    val kind: PrizeKind = PrizeKind.COMMAND,
    val icon: PrizeIcon? = null,
    val commands: List<String> = emptyList(),
)

@Serializable
data class Tier(@Range(min = 5, max = 1000) val votes: Int = 5, @NotBlank val name: String)

@Serializable
data class RewardsFile(
    @Comment("The prizes of the vote wheel.")
    val wheel: List<Prize> = listOf(Prize("diamonds", 10), Prize("emeralds", 5), Prize("coal", 1)),
    val sites: Map<String, Prize> = mapOf("planet" to Prize("planet", 3)),
    val tiers: List<Tier> = emptyList(),
    val broadcast: List<String> = listOf("Thanks for voting"),
)

@Serializable
data class OnlyLines(val rewards: List<String> = emptyList())

/** The chest editor's lists and maps: their screens, entries added, copied, moved and deleted, and the plugin's hooks. */
class ListEditorTest {
    @TempDir
    lateinit var directory: Path

    private fun rewards(): ConfigFile<RewardsFile> = SculkConfig.load<RewardsFile>(directory.resolve("rewards.yml")).getOrThrow()

    private fun TestScope.editor(hooks: EntryLooks = EntryLooks()) = EditorHarness(rewards(), backgroundScope, hooks = hooks)

    private fun EditorHarness<RewardsFile>.open(path: String) {
        menu.click(slotOf(path))
    }

    private fun EditorHarness<RewardsFile>.press(path: String, type: ClickType = ClickType.LEFT) {
        menu.click(slotOf(path), type)
    }

    private fun names(file: ConfigFile<RewardsFile>): List<String> = file.value.wheel.map { it.name }

    @Test
    fun `a list shows as one button with its count and opens to its entries under a breadcrumb title`() = runTest {
        val rewards = editor()
        assertEquals(listOf("wheel", "sites", "tiers", "broadcast"), rewards.shown(), "in the order the class declares them")
        assertEquals(listOf("The prizes of the vote wheel.", "3 entries", "Click to open"), rewards.lore("wheel"))
        rewards.open("wheel")
        assertEquals(" › wheel", rewards.menu.titleValues["where"])
        assertEquals(listOf("wheel[0]", "wheel[1]", "wheel[2]"), rewards.shown())
        assertEquals(
            listOf("name: diamonds", "weight: 10", "kind: command", "Left-click to open", "Shift-click to duplicate", "Press Q to delete"),
            rewards.lore("wheel[0]"),
            "without a hook an entry is summed up by its first settings",
        )
        rewards.open("wheel[2]")
        assertEquals(" › wheel › #3", rewards.menu.titleValues["where"])
        assertEquals("coal", rewards.current("wheel[2].name"))
        assertEquals("What the wheel shows.", rewards.lore("wheel[2].name").first(), "the first sentence of the comment")
        assertEquals(listOf("0 entries", "Click to open"), rewards.lore("wheel[2].commands"))
        rewards.menu.click(BACK)
        rewards.menu.click(BACK)
        assertEquals(EditorState(), rewards.menu.state)
    }

    @Test
    fun `a duplicate, a move and a delete stage in one draft and save at once`() = runTest {
        val rewards = editor()
        val written = mutableListOf<RewardsFile>()
        rewards.config.onChange { written += it }
        rewards.open("wheel")
        rewards.press("wheel[0]", ClickType.SHIFT_LEFT)
        assertEquals(4, rewards.shown().size, "the copy sits below the entry it copies")
        rewards.menu.click(ARRANGE)
        assertEquals(listOf("Left-click to move later", "Right-click to move earlier"), rewards.lore("wheel[3]").takeLast(2))
        rewards.press("wheel[3]", ClickType.RIGHT)
        rewards.menu.click(ARRANGE)
        rewards.press("wheel[1]", ClickType.DROP)
        rewards.press("wheel[1]", ClickType.DROP)
        assertEquals(listOf("diamonds", "emeralds", "coal"), names(rewards.config), "nothing is written before Save")
        assertTrue(written.isEmpty())

        rewards.menu.click(SAVE)
        assertEquals("Saved 3 change(s).", rewards.messages.last())
        assertEquals(listOf("diamonds", "coal", "emeralds"), names(rewards.config))
        assertEquals(1, written.size, "one write for the whole draft")
        assertEquals(listOf("diamonds", "coal", "emeralds"), names(rewards()), "and the file holds it")
        assertFalse(DISCARD in rewards.menu.buttons)
    }

    @Test
    fun `a save is refused, and nothing written, when the list changed underneath the indices the draft holds`() = runTest {
        val rewards = editor()
        rewards.open("wheel")
        rewards.press("wheel[1]", ClickType.DROP)
        rewards.press("wheel[1]", ClickType.DROP)
        // Someone else puts an entry first, so index 1 now names diamonds, not emeralds.
        rewards.config.update(listOf(ConfigEdit.Insert("wheel[0]"), ConfigEdit.Set("wheel[0].name", "gold"))).getOrThrow()

        rewards.menu.click(SAVE)
        val said = rewards.messages.last()
        assertTrue(said.startsWith("Not saved: rewards.yml: wheel: expected wheel as it was when it was read"), said)
        assertTrue(said.endsWith("Open it again and redo the change."), said)
        assertEquals(listOf("gold", "diamonds", "emeralds", "coal"), names(rewards.config))
        assertTrue(rewards.saved.isEmpty())
    }

    @Test
    fun `an answer typed after the list changed underneath the entry clicked is refused, and no entry changes`() = runTest {
        val rewards = editor()
        rewards.open("wheel")
        rewards.open("wheel[2]")
        rewards.press("wheel[2].name")
        runCurrent()
        // While the question is open someone else puts an entry first, so index 2 now names emeralds, not coal.
        rewards.config.update(listOf(ConfigEdit.Insert("wheel[0]"), ConfigEdit.Set("wheel[0].name", "gold"))).getOrThrow()
        assertNull(rewards.prompts.texts.single().answer("charcoal"))
        runCurrent()
        assertStale(rewards.messages.last(), "Not changed")
        assertTrue(rewards.prompts.texts.isEmpty(), "the stale question is not asked again")
        assertEquals(EditorState().into("wheel").into("wheel[2]"), rewards.reopened.last())

        rewards.menu.click(SAVE)
        assertEquals("Nothing changed.", rewards.messages.last())
        assertEquals(listOf("gold", "diamonds", "emeralds", "coal"), names(rewards()))
    }

    @Test
    fun `a second Q press after the list changed underneath the first is refused, and no entry is deleted`() = runTest {
        val rewards = editor()
        rewards.open("wheel")
        rewards.press("wheel[1]", ClickType.DROP)
        rewards.config.update(listOf(ConfigEdit.Insert("wheel[0]"), ConfigEdit.Set("wheel[0].name", "gold"))).getOrThrow()
        rewards.press("wheel[1]", ClickType.DROP)
        assertStale(rewards.messages.last(), "Not changed")

        rewards.menu.click(SAVE)
        assertEquals("Nothing changed.", rewards.messages.last())
        assertEquals(listOf("gold", "diamonds", "emeralds", "coal"), names(rewards()))
    }

    @Test
    fun `a dialog saved after the list changed underneath it is refused, and one shown after saves`() = runTest {
        val rewards = editor()
        fun form() = FakeDialog(DialogEditor(rewards.config, { true }, rewards.saves).spec("rewards.yml"), rewards.player)
        fun FakeDialog.keyOf(path: String) = spec.inputs.single { it.label == path }.key
        val stale = form()
        rewards.config.update(listOf(ConfigEdit.Insert("wheel[0]"), ConfigEdit.Set("wheel[0].name", "gold"))).getOrThrow()
        stale.press("Save", mapOf(stale.keyOf("wheel[2].name") to "charcoal"))
        assertStale(rewards.messages.last(), "Not saved")
        assertEquals(listOf("gold", "diamonds", "emeralds", "coal"), names(rewards()))

        val fresh = form()
        fresh.press("Save", mapOf(fresh.keyOf("wheel[3].name") to "charcoal"))
        assertEquals("Saved 1 change(s).", rewards.messages.last())
        assertEquals(listOf("gold", "diamonds", "emeralds", "charcoal"), names(rewards()))
    }

    private fun assertStale(said: String, lead: String) {
        assertTrue(said.startsWith("$lead: rewards.yml: wheel: expected wheel as it was when it was read"), said)
        assertTrue(said.endsWith("Open it again and redo the change."), said)
    }

    @Test
    fun `a map key that is taken is refused before anything is staged, and asked again`() = runTest {
        val rewards = editor()
        rewards.open("sites")
        rewards.menu.click(ADD)
        runCurrent()
        rewards.prompts.texts.single().answer("planet")
        runCurrent()
        assertEquals(listOf("Not changed: sites already has 'planet'."), rewards.messages)
        assertFalse(DISCARD in rewards.menu.buttons, "nothing was staged")

        assertNull(rewards.prompts.texts.single().answer("vote.io"))
        runCurrent()
        assertEquals(EditorState().into("sites").into("sites.\"vote.io\""), rewards.reopened.last(), "the new entry opens")
        rewards.press("sites.planet", ClickType.SHIFT_RIGHT)
        runCurrent()
        assertNull(rewards.prompts.texts.single().answer("earth"))
        runCurrent()
        rewards.menu.click(SAVE)
        assertEquals(listOf("earth", "vote.io"), rewards.config.value.sites.keys.toList())
    }

    @Test
    fun `Q asks for a second press, which lapses after three seconds or at any other click`() = runTest {
        val rewards = editor()
        rewards.open("wheel")
        rewards.press("wheel[0]", ClickType.DROP)
        assertEquals("Press Q again to delete", rewards.lore("wheel[0]").last())
        rewards.now += 3_001
        rewards.menu.tick(20)
        assertEquals("Press Q to delete", rewards.lore("wheel[0]").last(), "the lore turns back once it lapses")
        rewards.press("wheel[0]", ClickType.DROP)
        assertEquals(3, rewards.shown().size, "a press after the lapse starts over")

        rewards.menu.click(ARRANGE)
        assertFalse("Press Q again to delete" in rewards.lore("wheel[0]"), "another click drops it")
        rewards.press("wheel[0]", ClickType.DROP)
        assertEquals(3, rewards.shown().size)
        rewards.now += 2_000
        rewards.press("wheel[0]", ClickType.DROP)
        assertEquals(listOf("wheel[0]", "wheel[1]"), rewards.shown())
        rewards.menu.click(SAVE)
        assertEquals(listOf("emeralds", "coal"), names(rewards.config))
    }

    @Test
    fun `an item dropped on an item setting fills it, and the player keeps the item`() = runTest {
        val hooks = EntryLooks {
            fromItem(PrizeIcon.serializer()) { stack ->
                val read = PrizeIcon(stack.type.name.lowercase(), stack.amount)
                // A careless hook: it is handed a copy, so this takes nothing from the player.
                stack.amount = 0
                read
            }
        }
        val rewards = editor(hooks)
        rewards.open("wheel")
        rewards.open("wheel[0]")
        assertEquals(
            listOf("Not set", "Click to set", "Drop an item here to fill it in", "Shift-click to fill it from your hand"),
            rewards.lore("wheel[0].icon"),
        )
        val cursor = TestStack(Material.DIAMOND, 5)
        rewards.cursor = cursor
        rewards.press("wheel[0].icon")
        assertSame(cursor, rewards.cursor, "the cursor keeps its item")
        assertEquals(5, cursor.amount)
        assertEquals(EditorState().into("wheel").into("wheel[0]"), rewards.menu.state, "filling does not open it")

        rewards.cursor = null
        val hand = TestStack(Material.EMERALD, 2)
        rewards.hand = hand
        rewards.press("wheel[0].icon", ClickType.LEFT)
        assertEquals(EditorState().into("wheel").into("wheel[0]").into("wheel[0].icon"), rewards.menu.state, "a plain click opens it")
        rewards.menu.click(BACK)
        rewards.press("wheel[0].icon", ClickType.SHIFT_LEFT)
        assertEquals(2, hand.amount)
        rewards.menu.click(SAVE)
        assertEquals(PrizeIcon("emerald", 2), rewards.config.value.wheel[0].icon)
        assertTrue(rewards.messages.none { it.startsWith("Not") }, rewards.messages.toString())
    }

    @Test
    fun `an entry added while holding an item starts from it, and the item stays where it was`() = runTest {
        val hooks = EntryLooks { fromItem(Prize.serializer()) { stack -> Prize(stack.type.name.lowercase(), stack.amount) } }
        val rewards = editor(hooks)
        val held = TestStack(Material.GOLD_INGOT, 7)
        rewards.hand = held
        rewards.open("wheel")
        rewards.menu.click(ADD)
        assertEquals(EditorState().into("wheel").into("wheel[3]"), rewards.menu.state, "the new entry opens")
        assertEquals("gold_ingot (unsaved)", rewards.current("wheel[3].name"))
        assertEquals(7, held.amount)
        rewards.menu.click(SAVE)
        assertEquals(Prize("gold_ingot", 7), rewards.config.value.wheel[3])
    }

    @Test
    fun `a set section clears after two Q presses`() = runTest {
        val rewards = editor()
        rewards.config.update(listOf(ConfigEdit.Insert("wheel[0].icon"))).getOrThrow()
        rewards.open("wheel")
        rewards.open("wheel[0]")
        assertTrue("Press Q to clear" in rewards.lore("wheel[0].icon"))
        rewards.press("wheel[0].icon", ClickType.DROP)
        assertEquals("Press Q again to clear", rewards.lore("wheel[0].icon").last())
        rewards.press("wheel[0].icon", ClickType.DROP)
        assertEquals("Not set", rewards.lore("wheel[0].icon").first())
        rewards.menu.click(SAVE)
        assertNull(rewards.config.value.wheel[0].icon)
    }

    @Test
    fun `a new entry starts from its defaults, and what a save would refuse shows in red on it`() = runTest {
        val rewards = editor()
        rewards.open("tiers")
        rewards.menu.click(ADD)
        assertEquals(EditorState().into("tiers").into("tiers[0]"), rewards.menu.state)
        assertTrue(rewards.lore("tiers[0].name").any { it.startsWith("name: expected") }, rewards.lore("tiers[0].name").toString())
        rewards.menu.click(BACK)
        assertTrue(rewards.lore("tiers[0]").any { it.startsWith("name: expected") }, rewards.lore("tiers[0]").toString())
        rewards.menu.click(SAVE)
        assertTrue(rewards.messages.last().startsWith("Not saved: rewards.yml: tiers[0].name"), rewards.messages.last())
    }

    @Test
    fun `what a save would refuse is said in the operator's words, with the setting and its values as plain text`() = runTest {
        val words = ConfigAdminWords(problem = "<path> braucht <expected>, hat <found>")
        val rewards = EditorHarness(rewards(), backgroundScope, ConfigAdminMenuConfig(words = words))
        rewards.open("tiers")
        rewards.menu.click(ADD)
        val own = rewards.lore("tiers[0].name").single { " braucht " in it }
        assertTrue(own.startsWith("name braucht text that is not blank, hat "), own)
        rewards.menu.click(BACK)
        assertEquals(own, rewards.lore("tiers[0]").single { " braucht " in it }, "the entry names the setting inside it")
        rewards.menu.click(BACK)
        val save = EditorHarness.render(rewards.menu.items.getValue(SAVE)).last()
        assertTrue(save.startsWith("tiers[0].name braucht "), save)
    }

    @Test
    fun `a list of text appends through a prompt, edits in place, and deletes with Q`() = runTest {
        val rewards = editor()
        rewards.open("broadcast")
        rewards.menu.click(ADD)
        runCurrent()
        assertNull(rewards.prompts.texts.single().answer("Vote again tomorrow"))
        runCurrent()
        assertEquals(EditorState().into("broadcast"), rewards.reopened.last())
        // The harness records the reopen; a tick draws the menu again as reopening it would.
        rewards.menu.tick(20)
        assertEquals("Vote again tomorrow (unsaved)", rewards.current("broadcast[1]"))
        rewards.press("broadcast[0]")
        runCurrent()
        val edit = rewards.prompts.texts.single()
        assertEquals("Thanks for voting", edit.question.initial)
        assertNull(edit.answer("Thank you"))
        runCurrent()
        rewards.press("broadcast[1]", ClickType.DROP)
        rewards.press("broadcast[1]", ClickType.DROP)
        rewards.menu.click(SAVE)
        assertEquals(listOf("Thank you"), rewards.config.value.broadcast)
    }

    @Test
    fun `a look hook gives entries their icon and a summary of the unsaved values`() = runTest {
        val hooks = EntryLooks {
            look(Prize.serializer()) { prize -> EntryLook(item(Material.DIAMOND), listOf("${prize.name} weighs ${prize.weight}")) }
        }
        val rewards = editor(hooks)
        rewards.open("wheel")
        assertEquals(Material.DIAMOND, rewards.menu.items.getValue(rewards.slotOf("wheel[0]")).type)
        assertEquals("diamonds weighs 10", rewards.lore("wheel[0]").first())
        rewards.open("wheel[0]")
        rewards.press("wheel[0].weight")
        rewards.menu.click(BACK)
        assertEquals("diamonds weighs 11", rewards.lore("wheel[0]").first())
        assertEquals("1 unsaved", rewards.lore("wheel[0]")[1])
    }

    @Test
    fun `a look hook also dresses a section that holds its type, and the operator's own look goes first`() = runTest {
        val hooks =
            EntryLooks { look(PrizeIcon.serializer()) { EntryLook(item(Material.DIAMOND), listOf("${it.amount} x ${it.material}")) } }
        val path = directory.resolve("rewards.yml")
        path.writeText("wheel:\n  - name: diamonds\n    icon: { material: diamond, amount: 3 }\n")
        val rewards = editor(hooks)
        rewards.open("wheel")
        rewards.open("wheel[0]")
        assertEquals(Material.DIAMOND, rewards.menu.items.getValue(rewards.slotOf("wheel[0].icon")).type)
        assertTrue("3 x diamond" in rewards.lore("wheel[0].icon"), "${rewards.lore("wheel[0].icon")}")

        val look = ConfigAdminMenuConfig(sections = mapOf("wheel[0].icon" to MenuItemConfig(material = "item_frame")))
        val restyled = EditorHarness(rewards.config, backgroundScope, look, hooks = hooks)
        restyled.open("wheel")
        restyled.open("wheel[0]")
        assertEquals(Material.ITEM_FRAME, restyled.menu.items.getValue(restyled.slotOf("wheel[0].icon")).type)
    }

    @Test
    fun `the operator's look for one entry goes before the plugin's, which still sums it up`() = runTest {
        val hooks = EntryLooks { look(Prize.serializer()) { EntryLook(item(Material.DIAMOND), listOf("weighs ${it.weight}")) } }
        val sections = mapOf("wheel[0]" to MenuItemConfig(material = "item_frame"), "sites.planet" to MenuItemConfig(material = "clock"))
        val rewards = EditorHarness(rewards(), backgroundScope, ConfigAdminMenuConfig(sections = sections), hooks = hooks)
        fun type(path: String) = rewards.menu.items.getValue(rewards.slotOf(path)).type
        rewards.open("wheel")
        assertEquals(listOf(Material.ITEM_FRAME, Material.DIAMOND), listOf(type("wheel[0]"), type("wheel[1]")))
        assertEquals("weighs 10", rewards.lore("wheel[0]").first())
        rewards.menu.click(BACK)
        rewards.open("sites")
        assertEquals(Material.CLOCK, type("sites.planet"))
        assertEquals("weighs 3", rewards.lore("sites.planet").first())
    }

    @Test
    fun `an editor can start inside an entry, with every list above it on the way back`() = runTest {
        val rewards = editor()
        assertEquals(EditorState().into("wheel").into("wheel[1]"), rewards.editor.startAt("wheel[1]"))
        assertNull(rewards.editor.startAt("wheel[9]"))
        assertNull(rewards.editor.startAt("broadcast[0]"), "a line of text does not open")
    }

    @Test
    fun `a file holding only an empty list opens for its first entry, unless the filter refuses that entry`() = runTest {
        val config = SculkConfig.load<OnlyLines>(directory.resolve("lines.yml")).getOrThrow()
        val lines = EditorHarness(config, backgroundScope)
        assertEquals(EditorState(), lines.editor.startAt(""))
        assertEquals(EditorState().into("rewards"), lines.editor.startAt("rewards"))
        lines.menu.click(lines.slotOf("rewards"))
        lines.menu.click(ADD)
        runCurrent()
        assertNull(lines.prompts.texts.single().answer("diamond"))
        runCurrent()
        lines.menu.click(SAVE)
        assertEquals(listOf("diamond"), config.value.rewards)

        config.save(OnlyLines()).getOrThrow()
        val refused = EditorHarness(config, backgroundScope, editable = { !it.path.startsWith("rewards[") })
        assertNull(refused.editor.startAt(""), "the editor has nothing to show")
        assertNull(refused.editor.startAt("rewards"))
    }

    @Test
    fun `a shift-click on a choice opens its choices, and picking one returns`() = runTest {
        val rewards = editor()
        rewards.open("wheel")
        rewards.open("wheel[0]")
        rewards.press("wheel[0].kind", ClickType.SHIFT_LEFT)
        assertTrue(rewards.menu.state.here.choosing)
        assertEquals(" › wheel › #1 › kind", rewards.menu.titleValues["where"])
        rewards.menu.click(2)
        assertEquals(EditorState().into("wheel").into("wheel[0]"), rewards.menu.state)
        assertEquals("item (unsaved)", rewards.current("wheel[0].kind"))
    }

    @Test
    fun `an emptied phrase or line leaves no line behind, in the list of choices, on an entry or on Save`() = runTest {
        val looks = listOf(
            ConfigAdminMenuConfig(words = ConfigAdminWords(choose = "", chosen = ""), lines = ConfigAdminLines(hint = "» <hint>")),
            ConfigAdminMenuConfig(lines = ConfigAdminLines(hint = "", confirm = "", problem = "")),
        )
        looks.forEach { look ->
            val rewards = EditorHarness(rewards(), backgroundScope, look)
            rewards.open("wheel")
            rewards.open("wheel[0]")
            rewards.press("wheel[0].kind", ClickType.SHIFT_LEFT)
            assertEquals(List(3) { emptyList<String>() }, (0..2).map { EditorHarness.render(rewards.menu.items.getValue(it)) })
        }
        val bare = EditorHarness(rewards(), backgroundScope, looks.last())
        bare.open("wheel")
        bare.press("wheel[0]", ClickType.DROP)
        assertEquals(listOf("name: diamonds", "weight: 10", "kind: command"), bare.lore("wheel[0]"))
        bare.menu.click(BACK)
        bare.open("tiers")
        bare.menu.click(ADD)
        assertEquals(listOf("1 unsaved change(s)"), EditorHarness.render(bare.menu.items.getValue(SAVE)))
    }

    private companion object {
        const val BACK = 45
        const val ADD = 47
        const val SAVE = 49
        const val ARRANGE = 51
        const val DISCARD = 53
    }
}
