@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit.paper

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

class FakePlayerTest {
    @Test
    fun `a fake player answers who it is and the permissions it was given`() {
        val id = UUID.randomUUID()
        val steve = FakePlayer("Steve", id, setOf("shop.buy")).player
        assertEquals("Steve", steve.name)
        assertEquals(id, steve.uniqueId)
        assertTrue(steve.hasPermission("shop.buy"))
        assertFalse(steve.hasPermission("shop.admin"))
        assertFalse(steve.isOp)
    }

    @Test
    fun `two fake players are equal exactly when their ids are`() {
        assertEquals(FakePlayer("Steve").player, FakePlayer("Steve").player)
        assertNotEquals(FakePlayer("Steve").player, FakePlayer("Alex").player)
        assertEquals(FakePlayer("Steve").player.hashCode(), FakePlayer("Steve").player.hashCode())
    }

    @Test
    fun `messages and adventure sounds sent to a fake player are recorded in order`() {
        val fake = FakePlayer()
        val click = Sound.sound(Key.key("ui.button.click"), Sound.Source.MASTER, 1f, 1f)
        fake.player.sendMessage(Component.text("hi"))
        fake.player.sendMessage("plain")
        fake.player.playSound(click)
        assertEquals(listOf(Component.text("hi"), Component.text("plain")), fake.messages)
        assertEquals(listOf(click), fake.sounds)
    }

    @Test
    fun `a fake player refuses what it cannot model rather than answering a default`() {
        val refused = assertThrows<UnsupportedOperationException> { FakePlayer().player.location }
        assertTrue(refused.message.orEmpty().contains("getLocation"), refused.message)
    }
}
