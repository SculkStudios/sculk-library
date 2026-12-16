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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.Comment
import studio.sculk.config.ConfigFile
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuItemConfig
import studio.sculk.item.item
import studio.sculk.task.Answer
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class WideSettings(
    val a: Boolean = true,
    val b: Boolean = true,
    val c: Boolean = true,
    val d: Boolean = true,
    val e: Boolean = true,
    val f: Boolean = true,
    val g: Boolean = true,
    val h: Boolean = true,
    val i: Boolean = true,
    val j: Boolean = true,
    val k: Boolean = true,
    val l: Boolean = true,
)

private const val WORD = "abcdefghijklmnopqrstuvwxy "
private const val WORDS = WORD + WORD + WORD + WORD + WORD + WORD + WORD + WORD
private const val PARAGRAPH = WORDS + WORDS + WORDS + WORDS + WORDS + WORDS + WORDS + WORDS

@Serializable
data class Wordy(@Comment(PARAGRAPH + PARAGRAPH + PARAGRAPH + PARAGRAPH + PARAGRAPH) val open: Boolean = true)

/** The chest front end of the config editor: what each click stages, and how Save, Discard and typing behave. */
class ChestEditorTest {
    @TempDir
    lateinit var directory: Path

    private fun shop(): ConfigFile<ShopSettings> = SculkConfig.load<ShopSettings>(directory.resolve("shop.yml")).getOrThrow()

    private fun TestScope.editor(look: ConfigAdminMenuConfig = ConfigAdminMenuConfig()) = EditorHarness(shop(), backgroundScope, look)

    private val saveSlot = 49
    private val discardSlot = 53

    @Test
    fun `a click on a toggle stages the switch, and a second click takes it back`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("open"))
        assertEquals("false (unsaved)", shop.current("open"))
        assertEquals(true, shop.config.value.open, "nothing is written before Save")
        shop.menu.click(shop.slotOf("open"), ClickType.RIGHT)
        assertEquals("true", shop.current("open"))
        assertFalse(53 in shop.menu.buttons, "no discard button without unsaved changes")
    }

    @Test
    fun `a left click moves a choice forward and a right click moves it back, wrapping around`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("difficulty"))
        assertEquals("hard (unsaved)", shop.current("difficulty"))
        shop.menu.click(shop.slotOf("difficulty"))
        assertEquals("easy (unsaved)", shop.current("difficulty"))
        shop.menu.click(shop.slotOf("difficulty"), ClickType.RIGHT)
        assertEquals("hard (unsaved)", shop.current("difficulty"))
        assertTrue("One of easy, normal, hard." in shop.lore("difficulty"))
    }

    @Test
    fun `left and right step a number by one and shift by ten`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("slots"))
        assertEquals("28 (unsaved)", shop.current("slots"))
        shop.menu.click(shop.slotOf("slots"), ClickType.SHIFT_RIGHT)
        assertEquals("18 (unsaved)", shop.current("slots"))
        shop.menu.click(shop.slotOf("slots"), ClickType.RIGHT)
        shop.menu.click(shop.slotOf("tax"), ClickType.SHIFT_LEFT)
        assertEquals("17 (unsaved)", shop.current("slots"))
        assertEquals("0.2 (unsaved)", shop.current("tax"), "a bounded decimal steps by a hundredth of its range")
        assertTrue("From 1 to 54." in shop.lore("slots"))
    }

    @Test
    fun `a step past the range stops at its bound, and a click at the bound is refused with a message`() = runTest {
        val shop = editor()
        repeat(3) { shop.menu.click(shop.slotOf("slots"), ClickType.SHIFT_LEFT) }
        assertEquals("54 (unsaved)", shop.current("slots"))
        assertTrue(shop.messages.isEmpty())
        shop.menu.click(shop.slotOf("slots"))
        assertEquals(listOf("slots is at most 54."), shop.messages)
        assertEquals("54 (unsaved)", shop.current("slots"))
    }

    @Test
    fun `typed text that passes the configuration's checks is staged and saved, and the menu comes back`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("title"))
        runCurrent()
        val asked = shop.prompts.texts.single()
        assertEquals("Shop", asked.question.initial)
        assertNull(asked.answer("Market"))
        runCurrent()
        assertEquals(listOf(EditorState()), shop.reopened)
        shop.menu.click(saveSlot)
        assertEquals("Market", shop.config.value.title)
    }

    @Test
    fun `refused text is explained and asked again, and the old value stays when the operator gives up`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("title"))
        runCurrent()
        shop.prompts.texts.single().answer(" ")
        runCurrent()
        assertTrue(shop.messages.single().startsWith("Not changed: shop.yml: title"), shop.messages.toString())
        val again = shop.prompts.texts.single()
        assertEquals(" ", again.question.initial, "the operator corrects what they typed")
        again.cancel(Answer.Reason.CLOSED)
        runCurrent()
        assertEquals(1, shop.reopened.size)
        shop.menu.click(saveSlot)
        assertEquals("Nothing changed.", shop.messages.last())
        assertEquals("Shop", shop.config.value.title)
    }

    @Test
    fun `a number typed after pressing Q is checked against its range`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("slots"), ClickType.DROP)
        runCurrent()
        shop.prompts.texts.single().answer("99")
        runCurrent()
        assertTrue(shop.messages.single().startsWith("Not changed: shop.yml: slots"), shop.messages.toString())
        shop.prompts.texts.single().answer("45")
        runCurrent()
        shop.menu.click(saveSlot)
        assertEquals(45, shop.config.value.slots)
    }

    @Test
    fun `a player who leaves while typing gets no menu back`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("title"))
        runCurrent()
        shop.prompts.texts.single().cancel(Answer.Reason.LEFT)
        runCurrent()
        assertTrue(shop.reopened.isEmpty())
    }

    @Test
    fun `save writes every staged change at once, runs the reload listeners and reports who changed what`() = runTest {
        val shop = editor()
        val reloaded = mutableListOf<ShopSettings>()
        shop.config.onChange { reloaded += it }
        shop.menu.click(shop.slotOf("open"))
        shop.menu.click(shop.slotOf("slots"))
        shop.menu.click(saveSlot)
        assertEquals(false, shop.config.value.open)
        assertEquals(28, shop.config.value.slots)
        assertTrue("slots: 28" in shop.config.path.readText())
        assertEquals(listOf(shop.config.value), reloaded)
        assertEquals(listOf("open", "slots"), shop.saved.single().paths)
        assertEquals("Saved 2 change(s).", shop.messages.single())
        assertEquals("false", shop.current("open"), "saved values show as saved")
    }

    @Test
    fun `a second click on save while the first is being written saves nothing more`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("open"))
        shop.holdSaves = true
        shop.menu.click(saveSlot)
        shop.menu.click(saveSlot)
        assertEquals(1, shop.held.size, "one write for one draft")
        assertEquals("Saving; try again in a moment.", shop.messages.single())
        shop.held.single().invoke()
        assertEquals(false, shop.config.value.open)
        assertEquals(1, shop.saved.size)
        assertEquals(listOf("Saving; try again in a moment.", "Saved 1 change(s)."), shop.messages)
    }

    @Test
    fun `staff who lose the permission while the editor is open save nothing and keep their changes`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("open"))
        shop.granted = false
        shop.menu.click(saveSlot)
        assertEquals("Not saved: you may no longer edit this configuration.", shop.messages.single())
        assertEquals(true, shop.config.value.open)
        assertEquals("false (unsaved)", shop.current("open"))
        assertTrue(shop.saved.isEmpty())
    }

    @Test
    fun `discard drops every staged change`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("open"))
        shop.menu.click(shop.slotOf("slots"))
        shop.menu.click(discardSlot)
        assertEquals("Discarded 2 change(s).", shop.messages.single())
        assertEquals("true", shop.current("open"))
        shop.menu.click(saveSlot)
        assertEquals("Nothing changed.", shop.messages.last())
    }

    @Test
    fun `closing with unsaved changes says they were discarded, but closing for a question does not`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("open"))
        shop.menu.click(shop.slotOf("title"))
        runCurrent()
        shop.menu.close()
        assertTrue(shop.messages.isEmpty(), shop.messages.toString())
        shop.prompts.texts.single().cancel(Answer.Reason.CLOSED)
        runCurrent()
        val reopened = EditorHarness(shop.config, backgroundScope)
        reopened.menu.click(reopened.slotOf("open"))
        reopened.menu.close()
        assertEquals(listOf("Closed without saving: 1 change(s) discarded."), reopened.messages)
    }

    @Test
    fun `a nested section opens beneath the menu and back returns to it`() = runTest {
        val shop = editor()
        shop.menu.click(shop.slotOf("storage"))
        assertEquals(" › storage", shop.menu.titleValues["where"])
        assertEquals(setOf("storage.host", "storage.port"), shop.menu.items.values.mapNotNull { it.values["path"] }.toSet())
        shop.menu.click(shop.slotOf("storage.port"))
        shop.menu.click(45)
        assertEquals(EditorState(), shop.menu.state)
        assertEquals(listOf("2 setting(s)", "1 unsaved", "Click to open"), shop.lore("storage"))
    }

    @Test
    fun `settings beyond one page are paged with arrows`() = runTest {
        val wide = SculkConfig.load<WideSettings>(directory.resolve("wide.yml")).getOrThrow()
        val editor = EditorHarness(wide, backgroundScope, ConfigAdminMenuConfig(rows = 2))
        assertEquals(9, editor.menu.items.values.count { it.values["path"] != null })
        assertFalse(12 in editor.menu.buttons, "no previous page on the first")
        editor.menu.click(14)
        assertEquals(1, editor.menu.state.here.page)
        assertEquals(setOf("j", "k", "l"), editor.menu.items.values.mapNotNull { it.values["path"] }.toSet())
        editor.menu.click(12)
        assertEquals(0, editor.menu.state.here.page)
    }

    @Test
    fun `a setting read from the environment is shown locked and a click points to the file`() = runTest {
        directory.resolve("shop.yml").writeText("title: \${SHOP_TITLE}\n")
        val environment = mapOf("SHOP_TITLE" to "s3cret")
        val config = SculkConfig.load<ShopSettings>(directory.resolve("shop.yml")) { this.environment = environment::get }.getOrThrow()
        val shop = EditorHarness(config, backgroundScope)
        assertEquals(Material.BARRIER, shop.menu.items.getValue(shop.slotOf("title")).type)
        assertTrue("Set from the environment; edit it in the file." in shop.lore("title"))
        shop.menu.click(shop.slotOf("title"))
        assertEquals("title: Set from the environment; edit it in the file.", shop.messages.single())
        assertTrue(shop.prompts.asked.isEmpty())
    }

    @Test
    fun `an operator's look replaces the items, names and lore, with the setting's values as placeholders`() = runTest {
        val look = ConfigAdminMenuConfig(
            toggleOn = MenuItemConfig(material = "lime_candle", name = "<success><setting>", lore = listOf("Now <current>, saved <saved>")),
            save = MenuItemConfig(material = "emerald_block", name = "Save <count>"),
            filler = null,
        )
        val shop = editor(look)
        val open = shop.menu.items.getValue(shop.slotOf("open"))
        assertEquals(Material.LIME_CANDLE, open.type)
        assertEquals(listOf("Now true, saved true"), shop.lore("open"))
        assertEquals(Material.EMERALD_BLOCK, shop.menu.items.getValue(saveSlot).type)
        assertFalse(46 in shop.menu.items, "no filler")
    }

    @Test
    fun `every phrase in an item's lore can be reworded, and an empty hint is left out`() = runTest {
        val words = ConfigAdminWords(
            switch = "Klicken zum Umschalten",
            addStep = "Linksklick: +<step>",
            takeStep = "",
            largeStep = "",
            typeNumber = "",
            range = "<from> bis <to>",
            open = "<red>Öffnen",
        )
        val shop = editor(ConfigAdminMenuConfig(words = words))
        assertEquals("Klicken zum Umschalten", shop.lore("open").last())
        assertEquals(listOf("Current: 27", "1 bis 54", "Linksklick: +1"), shop.lore("slots"))
        assertEquals("<red>Öffnen", shop.lore("storage").last(), "a phrase is text, never markup")
    }

    @Test
    fun `a section takes the look written for its path, and the others keep the common one`() = runTest {
        val look = ConfigAdminMenuConfig(sections = mapOf("storage" to MenuItemConfig(material = "ender_chest", name = "Database")))
        val shop = editor(look)
        val storage = shop.menu.items.getValue(shop.slotOf("storage"))
        assertEquals(Material.ENDER_CHEST, storage.type)
        assertEquals("Database", storage.name)
        assertEquals(listOf("2 setting(s)", "Click to open"), shop.lore("storage"))
    }

    @Test
    fun `an editor opened on a section starts there and goes back up to the whole file`() = runTest {
        val shop = editor()
        assertEquals(EditorState().into("storage"), shop.editor.startAt("storage"))
        assertEquals(EditorState(), shop.editor.startAt(""))
        assertNull(shop.editor.startAt("storage.port"), "a setting is no section")
        assertNull(shop.editor.startAt("nowhere"))
        val filtered = EditorHarness(shop.config, backgroundScope, editable = { !it.path.startsWith("storage") })
        assertNull(filtered.editor.startAt("storage"), "a section the filter keeps out does not open")
    }

    @Test
    fun `a long comment is wrapped between words instead of running off the screen`() {
        assertEquals(listOf("How many votes", "open the chest."), wrapped("How many votes open the chest.", 15, 2))
        assertEquals(listOf("a", "supercalifragilistic", "b"), wrapped("a supercalifragilistic b", 10, 3))
        assertEquals(listOf("How many votes…"), wrapped("How many votes open the chest.", 15, 1))
        assertEquals(emptyList<String>(), wrapped("", 10, 2))
    }

    @Test
    fun `a comment of any length leaves room for the value and the hints`() = runTest {
        val config = SculkConfig.load<Wordy>(directory.resolve("wordy.yml")).getOrThrow()
        val lore = EditorHarness(config, backgroundScope).lore("open")
        assertEquals(listOf("Current: true", "Click to switch"), lore.takeLast(2))
        assertEquals(12, lore.size, "ten lines of the comment")
        assertTrue(lore[9].endsWith("…"), lore[9])
    }

    @Test
    fun `a look with rows outside 2 to 6 is refused for the operator to fix`() {
        val refused = ConfigAdminMenuConfig(rows = 7).resolve { error("never made") }
        assertTrue(refused.toString().contains("rows"), refused.toString())
    }

    @Test
    fun `a broken item for a path the file does not have is passed over, and one for a section it has is named`() {
        val file = shop()
        val unknown = "storage.backup" to MenuItemConfig(material = "clock")
        fun resolved(vararg paths: String) = ConfigAdminMenuConfig(
            sections = paths.associateWith { MenuItemConfig(material = "clokc") } + unknown,
        ).resolve({ EditorPaths.has(file, it) }) { config ->
            Material.matchMaterial(config.material)?.let { SculkResult.success(item(it)) }
                ?: SculkFailure.InvalidInput("menu item.material", "an item material", config.material)
        }
        assertEquals(setOf("storage.backup"), resolved("wheel", "wheel.rewards[3]").getOrThrow().sections.keys)
        val failure = resolved("wheel", "storage") as SculkFailure.InvalidInput
        assertEquals("config editor menu sections storage (menu item.material)", failure.location)
        assertEquals("clokc", failure.received)
    }

    @Test
    fun `a setting's lore shows the first sentence of its comment, its value, its bounds and one hint per action`() = runTest {
        val shop = editor()
        assertEquals(listOf("Whether players can buy.", "Current: true", "Click to switch"), shop.lore("open"))
        assertEquals(
            listOf(
                "Current: 27",
                "From 1 to 54.",
                "Left-click to add 1",
                "Right-click to take 1 away",
                "Shift-click for steps of 10",
                "Press Q to type a value",
            ),
            shop.lore("slots"),
        )
        assertEquals(listOf("Current: Shop", "Must not be empty.", "Click to type a new value"), shop.lore("title"))
    }
}
