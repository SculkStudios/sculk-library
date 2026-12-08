@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.WrittenBook
import studio.sculk.presentation.testing.FakeBooks
import studio.sculk.presentation.testing.FakeTabListEntries
import java.lang.reflect.Proxy
import java.util.UUID

class ClientScreensTest {
    private fun player(name: String): Player {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        return Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getUniqueId" -> id
                "getName" -> name
                else -> null
            }
        } as Player
    }

    private val steve = player("Steve")
    private val alex = player("Alex")

    @Test
    fun `a book's values enter its pages unparsed, never as markup`() {
        val books = FakeBooks()
        val result = books.open(steve, "Rules", listOf("<b>Hello <name></b>"), mapOf("name" to "<red>Alex"))
        assertEquals(SculkResult.ok(), result)
        val page = books.opened.single().book.pages.single()
        assertEquals("Hello <red>Alex", PlainTextComponentSerializer.plainText().serialize(page))
    }

    @Test
    fun `a book that breaks a written book limit is refused as invalid input, not thrown`() {
        val books = FakeBooks()
        val tooMany = books.open(steve, "Long", List(WrittenBook.MAX_PAGES + 1) { "page" })
        val longTitle = books.open(steve, "x".repeat(WrittenBook.MAX_TITLE + 1), listOf("page"))
        val hugePage = books.open(steve, "Big", listOf("<v>"), mapOf("v" to "x".repeat(WrittenBook.MAX_PAGE_JSON)))
        assertTrue(tooMany is SculkFailure.InvalidInput, tooMany.toString())
        assertTrue(longTitle is SculkFailure.InvalidInput, longTitle.toString())
        assertTrue(hugePage is SculkFailure.InvalidInput, hugePage.toString())
        assertTrue(books.opened.isEmpty())
    }

    @Test
    fun `a name for everyone replaces a name one viewer was shown`() {
        val tab = FakeTabListEntries()
        tab.name(steve, alex, Component.text("Rival")).let { assertEquals(SculkResult.ok(), it) }
        assertEquals(Component.text("Rival"), tab.nameSeen(steve.uniqueId, alex.uniqueId))
        assertNull(tab.nameSeen(alex.uniqueId, alex.uniqueId))
        tab.name(alex, Component.text("Alex the Great"))
        assertEquals(Component.text("Alex the Great"), tab.nameSeen(steve.uniqueId, alex.uniqueId))
    }

    @Test
    fun `listing is per viewer and order is per player`() {
        val tab = FakeTabListEntries()
        tab.listed(steve, alex, false)
        tab.order(alex, 5)
        assertFalse(tab.isListed(steve.uniqueId, alex.uniqueId))
        assertTrue(tab.isListed(alex.uniqueId, steve.uniqueId))
        assertEquals(5, tab.orderOf(alex.uniqueId))
        tab.listed(steve, alex, true)
        assertTrue(tab.isListed(steve.uniqueId, alex.uniqueId))
    }

    @Test
    fun `paper's entries and a fake built without them refuse per-viewer names alike`() {
        val plugin = Proxy.newProxyInstance(Plugin::class.java.classLoader, arrayOf(Plugin::class.java)) { _, _, _ -> null } as Plugin
        val paper = PaperTabListEntries(plugin).name(steve, alex, Component.text("x"))
        val fake = FakeTabListEntries(perViewerNames = false).name(steve, alex, Component.text("x"))
        assertTrue(paper is SculkFailure.UnsupportedCapability, paper.toString())
        assertTrue(fake is SculkFailure.UnsupportedCapability, fake.toString())
    }
}
