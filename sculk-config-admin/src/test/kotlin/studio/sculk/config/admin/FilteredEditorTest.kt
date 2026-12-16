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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.Comment
import studio.sculk.config.ConfigEdit
import studio.sculk.config.ConfigField
import studio.sculk.config.ConfigFile
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuItemConfig
import studio.sculk.item.item
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

@Serializable
enum class Realm { PUBLIC, PRIVATE }

@Serializable
data class RealmsFile(
    val title: String = "Shop",
    val open: Boolean = true,
    val realms: Map<Realm, String> = emptyMap(),
    val doors: Map<Int, String> = emptyMap(),
    val switches: List<Boolean> = emptyList(),
    val groups: List<List<String>> = emptyList(),
)

@Serializable
data class OnlyGroups(val groups: List<List<String>> = emptyList())

@Serializable
data class OnlyRealms(val realms: Map<Realm, String> = emptyMap())

@Serializable
data class LongComment(
    @Comment(LONG, LONG)
    val open: Boolean = true,
)

private const val EIGHT = "abcdefgh"
private const val BLOCK = EIGHT + EIGHT + EIGHT + EIGHT + EIGHT + EIGHT + EIGHT + EIGHT
private const val PAGE = BLOCK + BLOCK + BLOCK + BLOCK + BLOCK + BLOCK + BLOCK + BLOCK
private const val HALF = PAGE + PAGE + PAGE + PAGE + PAGE + PAGE + PAGE + PAGE
private const val LONG = HALF + HALF + HALF + HALF

/** The chest editor beside settings it keeps out, changes made elsewhere while it is open, and large files. */
class FilteredEditorTest {
    @TempDir
    lateinit var directory: Path

    private fun without(vararg ends: String): (ConfigField) -> Boolean = { field -> ends.none { field.path.endsWith(it) } }

    private fun rewards(text: String = ""): ConfigFile<RewardsFile> {
        val file = directory.resolve("rewards.yml")
        if (text.isNotEmpty()) file.writeText(text.trimIndent() + "\n")
        return SculkConfig.load<RewardsFile>(file).getOrThrow()
    }

    private fun realms(text: String, environment: Map<String, String> = emptyMap()): ConfigFile<RealmsFile> {
        val file = directory.resolve("realms.yml").apply { writeText(text.trimIndent() + "\n") }
        return SculkConfig.load<RealmsFile>(file) { this.environment = environment::get }.getOrThrow()
    }

    private fun EditorHarness<*>.open(path: String, type: ClickType = ClickType.LEFT) = menu.click(slotOf(path), type)

    private fun TestScope.answer(editor: EditorHarness<*>, text: String): String? {
        runCurrent()
        return editor.prompts.texts.single().answer(text).also { runCurrent() }
    }

    @Test
    fun `an entry or section holding a setting kept out offers no deletion and refuses the first Q press`() = runTest {
        val config = rewards("wheel: [{name: a, icon: {material: paper, amount: 9}}, {name: b}]")
        val editor = EditorHarness(config, backgroundScope, editable = without(".amount"))
        editor.open("wheel")
        assertFalse("Press Q to delete" in editor.lore("wheel[0]"), editor.lore("wheel[0]").toString())
        assertTrue("Press Q to delete" in editor.lore("wheel[1]"), editor.lore("wheel[1]").toString())
        editor.open("wheel[0]", ClickType.DROP)
        assertEquals(
            listOf("Not changed: it would delete a setting this editor keeps out; edit it in the file."),
            editor.messages,
        )
        editor.open("wheel[0]")
        assertFalse(editor.lore("wheel[0].icon").any { "Q" in it }, editor.lore("wheel[0].icon").toString())
        editor.open("wheel[0].icon", ClickType.DROP)
        assertEquals(2, editor.messages.size, editor.messages.toString())
        assertEquals(0, editor.session.unsaved)
    }

    @Test
    fun `a whole-number key is taken or kept out however it is written`() = runTest {
        val editor = EditorHarness(realms("doors: {2: public, 3: other}"), backgroundScope, editable = without("doors.1"))
        editor.open("doors")
        editor.open("doors.2", ClickType.SHIFT_RIGHT)
        answer(editor, "01")
        assertTrue("keeps out" in editor.messages.last(), editor.messages.toString())
        answer(editor, "03")
        assertEquals("Not changed: doors already has '3'.", editor.messages.last())
        answer(editor, "+4")
        editor.menu.click(SAVE)
        assertEquals(setOf(4, 3), editor.config.value.doors.keys)
    }

    @Test
    fun `an answer for a setting locked while the question was open changes nothing and ends it`() = runTest {
        for (filter in listOf<(ConfigField) -> Boolean>({ true }, { !it.fromEnvironment })) {
            val config = realms("title: Shop", mapOf("SHOP_TITLE" to "Market"))
            val editor = EditorHarness(config, backgroundScope, editable = filter)
            editor.open("title")
            runCurrent()
            directory.resolve("realms.yml").writeText("title: \${SHOP_TITLE}\n")
            config.reload().getOrThrow()
            answer(editor, "Outlet")
            assertTrue(editor.prompts.texts.isEmpty())
            assertTrue("edit it in the file" in editor.messages.last(), editor.messages.toString())
            assertEquals(0, editor.session.unsaved)
        }
    }

    @Test
    fun `a form saved after its filter would refuse the change writes nothing`() = runTest {
        val editor = EditorHarness(realms("title: Shop"), backgroundScope, editable = without("title"))
        editor.saves.save(editor.player, editor.config, mapOf("title" to "Outlet"), emptyList())
        assertEquals("Not saved: it would change a setting this editor keeps out; edit it in the file.", editor.messages.last())
        assertEquals("Shop", editor.config.value.title)
    }

    @Test
    fun `the saved value shown beside an unsaved one is never that of an entry kept out`() = runTest {
        val look = ConfigAdminMenuConfig(lines = ConfigAdminLines(unsaved = "<current> was <saved>"))
        val config = rewards("broadcast: [A, internal, B]")
        val editor = EditorHarness(config, backgroundScope, look, editable = { it.current != "internal" })
        editor.open("broadcast")
        editor.menu.click(ARRANGE)
        editor.open("broadcast[0]")
        assertEquals(listOf("broadcast[1]", "broadcast[2]"), editor.shown())
        assertTrue(editor.shown().none { path -> editor.lore(path).any { "internal" in it } }, editor.lore("broadcast[1]").toString())
    }

    @Test
    fun `a plugin rule's words are withheld on the items and in chat while anything is kept out`() = runTest {
        for (at in listOf("wheel[0]", "")) {
            val config = SculkConfig.load<RewardsFile>(directory.resolve("rules.yml")) {
                validate { file -> ensure(file.wheel.size <= 3, at, "at most three") { "weight ${file.wheel.first().weight}" } }
            }.getOrThrow()
            val editor = EditorHarness(config, backgroundScope, editable = without(".weight"))
            editor.open("wheel")
            editor.menu.click(ADD)
            editor.menu.click(BACK)
            editor.menu.click(SAVE)
            val told = editor.messages + editor.menu.items.values.flatMap { EditorHarness.render(it) }
            assertFalse(told.any { "weight 10" in it || "at most" in it }, told.toString())
            assertEquals("Not saved: ${ConfigAdminWords().problemElsewhere}", editor.messages.last())
        }
    }

    @Test
    fun `a refused key names only the choices the filter lets in, and tells nothing of the others`() = runTest {
        for (text in listOf("realms: {public: a, private: b}", "realms: {public: a}")) {
            val editor = EditorHarness(realms(text), backgroundScope, editable = without("realms.private"))
            editor.open("realms")
            editor.menu.click(ADD)
            for (key in listOf("nowhere", "private")) {
                answer(editor, key)
                assertTrue(editor.messages.last().startsWith("Not changed: a key must be one of "), editor.messages.last())
                assertFalse("private" in editor.messages.last().lowercase(), editor.messages.last())
            }
        }
    }

    @Test
    fun `a click on an entry that moved since it was drawn acts on no entry at all`() = runTest {
        val config = rewards("sites: {public: {name: a}, private: {name: b}}")
        val editor = EditorHarness(config, backgroundScope, editable = { !it.path.startsWith("sites.private") })
        editor.open("sites")
        val slot = editor.slotOf("sites.public")
        config.update(listOf(ConfigEdit.Move("sites.public", 1))).getOrThrow()
        editor.menu.click(slot, ClickType.SHIFT_RIGHT)
        runCurrent()
        assertTrue(editor.prompts.texts.isEmpty(), editor.prompts.snapshot())

        val toggles = EditorHarness(realms("switches: [false, true]"), backgroundScope)
        toggles.open("switches")
        toggles.config.update(listOf(ConfigEdit.Insert("switches[0]"))).getOrThrow()
        toggles.open("switches[0]")
        assertEquals(0, toggles.session.unsaved)
        toggles.open("switches[0]")
        assertEquals(1, toggles.session.unsaved, "the redrawn entry takes the next click")
    }

    @Test
    fun `an entry added after the list changed underneath the button is not staged`() = runTest {
        val editor = EditorHarness(rewards(), backgroundScope)
        editor.open("wheel")
        editor.config.update(listOf(ConfigEdit.Insert("wheel[0]"))).getOrThrow()
        editor.menu.click(ADD)
        assertEquals(0, editor.session.unsaved)
        assertEquals("wheel", editor.menu.state.here.section)
    }

    @Test
    fun `a plugin's look is handed the values the filter judged and not those of a later change`() = runTest {
        val config = rewards("wheel: [{name: a}, {name: b}]")
        val hooks = EntryLooks {
            look(Prize.serializer()) { prize ->
                // The file changes while the menu is being drawn, between this entry and the next.
                config.update(listOf(ConfigEdit.Replace("wheel[1]", Prize.serializer(), Prize("b", icon = PrizeIcon("gold", 9)))))
                EntryLook(summary = listOf("${prize.name} x${prize.icon?.amount}"))
            }
        }
        val editor = EditorHarness(config, backgroundScope, editable = without(".amount"), hooks = hooks)
        editor.open("wheel")
        assertEquals("b xnull", editor.lore("wheel[1]").first())
    }

    @Test
    fun `a list or map opens when the filter lets in any entry it could hold, and not when it lets in none`() = runTest {
        val realms = SculkConfig.load<OnlyRealms>(directory.resolve("only-realms.yml")).getOrThrow()
        val second = EditorHarness(realms, backgroundScope, editable = { it.path == "realms.private" })
        assertNotNull(second.editor.startAt(""))
        assertNotNull(second.editor.startAt("realms"))
        val groups = SculkConfig.load<OnlyGroups>(directory.resolve("only-groups.yml")).getOrThrow()
        assertNull(EditorHarness(groups, backgroundScope, editable = { false }).editor.startAt(""))
        assertNotNull(EditorHarness(groups, backgroundScope).editor.startAt(""))
    }

    @Test
    fun `Discard waits for a save being written, and the changes stay`() = runTest {
        val editor = EditorHarness(realms("open: true"), backgroundScope)
        editor.holdSaves = true
        editor.open("open")
        editor.menu.click(SAVE)
        editor.menu.click(DISCARD)
        assertEquals("Saving; try again in a moment.", editor.messages.last())
        assertEquals(1, editor.session.unsaved)
        editor.held.single().invoke()
        assertFalse(editor.config.value.open)
        assertEquals(0, editor.session.unsaved)
    }

    @Test
    fun `a list no unsaved change reaches into any more may change elsewhere before the save`() = runTest {
        val config = realms("open: true\nswitches: [false]")
        val editor = EditorHarness(config, backgroundScope)
        editor.open("open")
        editor.open("switches")
        repeat(2) { editor.open("switches[0]") }
        assertEquals(1, editor.session.unsaved)
        config.update(listOf(ConfigEdit.Insert("switches[1]"))).getOrThrow()
        editor.menu.click(SAVE)
        assertEquals("Saved 1 change(s).", editor.messages.last())
    }

    @Test
    fun `a value that is wrong itself is refused though another problem was there first`() = runTest {
        val editor = EditorHarness(rewards(), backgroundScope)
        editor.open("tiers")
        repeat(2) {
            editor.menu.click(ADD)
            editor.menu.click(BACK)
        }
        editor.open("tiers[0]")
        editor.open("tiers[0].name")
        // The second tier has no name either, so this answer leaves a problem that is not its own.
        assertNull(answer(editor, "first"))
        assertTrue(editor.messages.isEmpty(), editor.messages.toString())
        editor.menu.click(BACK)
        editor.open("tiers[0]")
        editor.open("tiers[0].votes", ClickType.DROP)
        answer(editor, "1001")
        assertTrue(editor.messages.last().startsWith("Not changed: "), editor.messages.toString())
    }

    @Test
    fun `a new map entry starts from the item held when Add was clicked`() = runTest {
        val hooks = EntryLooks { fromItem(Prize.serializer()) { stack -> Prize(stack.type.name.lowercase()) } }
        val editor = EditorHarness(rewards(), backgroundScope, hooks = hooks)
        editor.open("sites")
        editor.hand = TestStack(Material.DIAMOND)
        editor.menu.click(ADD)
        editor.hand = TestStack(Material.EMERALD)
        answer(editor, "earth")
        editor.menu.click(SAVE)
        assertEquals("diamond", editor.config.value.sites["earth"]?.name)
    }

    @Test
    fun `Back from an entry opened by its path returns to the page that shows it`() = runTest {
        val config = rewards("wheel: [${List(10) { "{name: p$it}" }.joinToString()}]")
        val editor = EditorHarness(config, backgroundScope, ConfigAdminMenuConfig(rows = 2))
        val start = checkNotNull(editor.editor.startAt("wheel[9]"))
        assertEquals(EditorState.Stop("wheel", 1), start.up().here)
    }

    @Test
    fun `a refresh asks the plugin's looks again, and the ticks between do not`() = runTest {
        var material = Material.DIAMOND
        var asked = 0
        val hooks = EntryLooks {
            look(Prize.serializer()) {
                asked++
                EntryLook(item(material))
            }
        }
        val editor = EditorHarness(rewards("wheel: [{name: a}]"), backgroundScope, hooks = hooks)
        editor.open("wheel")
        repeat(3) { editor.menu.tick(20) }
        assertEquals(1, asked)
        material = Material.EMERALD
        editor.session.refresh()
        editor.menu.tick(20)
        assertEquals(Material.EMERALD, editor.menu.items.getValue(editor.slotOf("wheel[0]")).type)
    }

    @Test
    fun `a list of many empty lists is shown without reading the file once for each`() = runTest {
        val config = realms("groups: [${List(3_000) { "[]" }.joinToString()}]")
        val editor = EditorHarness(config, backgroundScope)
        assertTimeoutPreemptively(Duration.ofSeconds(20)) { editor.open("groups") }
        assertEquals("groups[0]", editor.shown().first())
    }

    @Test
    fun `whether the file has a path is answered from one reading of it`() {
        val config = rewards("sites: {vote.io: {name: a}}")
        val has = EditorPaths.existing(config)
        assertTrue(has("wheel") && has("wheel[2]") && has("sites.\"vote.io\"") && has("sites.\"vote.io\".name"))
        assertFalse(has("wheel[3]") || has("storage"))
        config.update(listOf(ConfigEdit.Insert("wheel[3]"))).getOrThrow()
        assertFalse(has("wheel[3]"))
    }

    @Test
    fun `a comment longer than an item's text may be still lets the menu open`() = runTest {
        val config = SculkConfig.load<LongComment>(directory.resolve("comment.yml")).getOrThrow()
        val look = ConfigAdminMenuConfig(sections = mapOf("open" to MenuItemConfig(material = "clock")))
        val editor = EditorHarness(config, backgroundScope, look)
        assertEquals(listOf("open"), editor.shown())
        assertTrue(editor.menu.items.getValue(editor.slotOf("open")).values.values.all { "$it".length <= 2_000 })
    }

    @Test
    fun `an entry's own look can show how many settings it holds`() = runTest {
        val look = ConfigAdminMenuConfig(sections = mapOf("wheel[0]" to MenuItemConfig(material = "clock", name = "Prize (<count>)")))
        val editor = EditorHarness(rewards("wheel: [{name: a}]"), backgroundScope, look, editable = without(".weight"))
        editor.open("wheel")
        assertEquals("2", editor.menu.items.getValue(editor.slotOf("wheel[0]")).values["count"].toString())
    }

    private companion object {
        const val BACK = 45
        const val ADD = 47
        const val SAVE = 49
        const val ARRANGE = 51
        const val DISCARD = 53
    }
}
