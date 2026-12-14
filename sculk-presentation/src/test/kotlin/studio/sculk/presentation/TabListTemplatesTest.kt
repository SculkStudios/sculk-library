@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.presentation.testing.FakeTabListEntries
import java.lang.reflect.Proxy
import java.util.UUID

class TabListTemplatesTest {
    private val plain = PlainTextComponentSerializer.plainText()
    private val entries = FakeTabListEntries()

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
    fun `a template name renders its values as text, never as markup`() {
        entries.name(steve, "<gray>[<rank>] <name>", mapOf("rank" to "<red>Admin", "name" to steve.name))
        assertEquals("[<red>Admin] Steve", plain.serialize(requireNotNull(entries.nameSeen(alex.uniqueId, steve.uniqueId))))
    }

    @Test
    fun `a per-viewer template name reaches only that viewer`() {
        assertEquals(SculkResult.ok(), entries.name(alex, steve, "<friend>", mapOf("friend" to "Your friend")))
        assertEquals("Your friend", plain.serialize(requireNotNull(entries.nameSeen(alex.uniqueId, steve.uniqueId))))
        assertEquals(null, entries.nameSeen(steve.uniqueId, steve.uniqueId))
    }
}
