@file:OptIn(SculkExperimental::class, ExperimentalCoroutinesApi::class)

package studio.sculk.config.admin

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.event.inventory.ClickType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigFile
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.text.Text
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The open editors a [ConfigAdmin] lists, what they hear when their file changes, and the replies an operator restyles. */
class ConfigAdminSessionTest {
    @TempDir
    lateinit var directory: Path

    private fun shop(): ConfigFile<ShopSettings> = SculkConfig.load<ShopSettings>(directory.resolve("shop.yml")).getOrThrow()

    private val saveSlot = 49

    @Test
    fun `an open editor is listed for its file until its player closes it`() = runTest {
        val shop = EditorHarness(shop(), backgroundScope)
        assertEquals(listOf(shop.session), shop.sessions.of(shop.config))
        assertTrue(shop.session.isOpen)
        shop.menu.click(shop.slotOf("open"))
        assertEquals(1, shop.session.unsaved)
        shop.menu.close()
        assertFalse(shop.session.isOpen)
        assertTrue(shop.sessions.of(shop.config).isEmpty())
    }

    @Test
    fun `a change made outside the editor tells its player and redraws it, keeping what they staged`() = runTest {
        val shop = EditorHarness(shop(), backgroundScope)
        shop.menu.click(shop.slotOf("open"))
        shop.config.path.writeText(shop.config.path.readText().replace("slots: 27", "slots: 30"))
        shop.config.reload().getOrThrow()
        assertEquals(listOf("shop.yml changed; the editor shows it as it is now."), shop.messages)
        assertEquals(1, shop.redraws)
        shop.menu.tick(20)
        assertEquals("30", shop.current("slots"))
        assertEquals("false (unsaved)", shop.current("open"))
    }

    @Test
    fun `a save from one editor names its player to the others, and the saver hears only that it saved`() = runTest {
        val config = shop()
        val daisy = EditorHarness(config, backgroundScope)
        val alex = EditorHarness(config, backgroundScope, registry = daisy.sessions, name = "Alex", id = UUID.randomUUID())
        assertEquals(2, daisy.sessions.of(config).size)
        alex.menu.click(alex.slotOf("open"))
        alex.menu.click(saveSlot)
        assertEquals(listOf("Saved 1 change(s)."), alex.messages)
        assertEquals(0, alex.redraws)
        assertEquals(listOf("Alex saved shop.yml; the editor shows it as it is now."), daisy.messages)
        assertEquals(1, daisy.redraws)
    }

    @Test
    fun `the last editor on a file to close stops listening to it`() = runTest {
        val config = shop()
        val daisy = EditorHarness(config, backgroundScope)
        daisy.menu.close()
        config.reload().getOrThrow()
        assertTrue(daisy.messages.none { "changed" in it }, daisy.messages.toString())
        assertEquals(0, daisy.redraws)
    }

    @Test
    fun `an operator's messages replace the replies, and an empty one is not sent`() = runTest {
        val chat = ConfigAdminMessages(saved = "<success>Gespeichert: <count>.", atMost = "", changedOnDisk = "")
        val shop = EditorHarness(shop(), backgroundScope, chat = chat)
        repeat(3) { shop.menu.click(shop.slotOf("slots"), ClickType.SHIFT_LEFT) }
        shop.menu.click(shop.slotOf("slots"))
        assertTrue(shop.messages.isEmpty(), shop.messages.toString())
        shop.menu.click(saveSlot)
        assertEquals(listOf("Gespeichert: 1."), shop.messages)
        shop.config.reload().getOrThrow()
        assertEquals(1, shop.messages.size, "an empty notice is not sent, and the editor still redraws")
        assertEquals(1, shop.redraws)
    }

    @Test
    fun `a value in a message is shown as text, never read as a tag`() {
        val chat = ConfigAdminMessages()
        val rendered = Text.DEFAULT.render(chat.savedByOther, "player" to "<red>Alex", "file" to "shop.yml")
        val plain = PlainTextComponentSerializer.plainText().serialize(rendered)
        assertTrue(plain.startsWith("<red>Alex saved shop.yml"), plain)
    }
}
