@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation.testing

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class FakeActionBarsTest {
    private val bars = FakeActionBars()
    private val steve = player("Steve")
    private val coins = Component.text("Coins: 10")

    private fun FakeActionBars.plain(player: Player): String? = showing(player)?.let(PlainTextComponentSerializer.plainText()::serialize)

    @Test
    fun `a message shows over the HUD's line and the line comes back when it ends`() {
        bars.hud(steve, coins)
        bars.show(steve, "+1 vote", 2.seconds)
        assertEquals("+1 vote", bars.plain(steve))
        bars.advance(39)
        assertEquals("+1 vote", bars.plain(steve))
        bars.advance(1)
        assertEquals(coins, bars.showing(steve))
    }

    @Test
    fun `the HUD redrawing under a message is never sent, and its newest line is what comes back`() {
        bars.hud(steve, coins)
        bars.show(steve, "+1 vote", 1.seconds)
        bars.hud(steve, Component.text("Coins: 11"))
        bars.hud(steve, Component.text("Coins: 12"))
        bars.advance(20)
        val plain = bars.sent(steve).map(PlainTextComponentSerializer.plainText()::serialize)
        assertEquals(listOf("Coins: 10", "+1 vote", "Coins: 12"), plain)
    }

    @Test
    fun `the highest priority shows, the newest of equal ones, and the next shows when it ends`() {
        bars.show(steve, "low", 5.seconds, priority = 0)
        val combat = bars.show(steve, "combat", 5.seconds, priority = 10)
        bars.show(steve, "newer low", 5.seconds, priority = 0)
        assertEquals("combat", bars.plain(steve))
        combat.close()
        assertEquals("newer low", bars.plain(steve))
    }

    @Test
    fun `a message ending with nothing beneath it clears the bar`() {
        bars.show(steve, "+1 vote", 1.seconds)
        bars.advance(20)
        assertNull(bars.showing(steve))
        assertEquals(Component.empty(), bars.sent(steve).last())
    }

    @Test
    fun `closing the scope a message belongs to ends it`() {
        val round = SculkScope.root("round", FakeExecutor()) {}
        bars.hud(steve, coins)
        bars.show(steve, "Round 1", 60.seconds, scope = round)
        round.close()
        assertEquals(coins, bars.showing(steve))
    }

    @Test
    fun `a queued message waits for the one queued before it and then shows for its whole duration`() {
        bars.queue(steve, "+1 vote", 2.seconds)
        bars.queue(steve, "streak 3", 1.seconds)
        assertEquals("+1 vote", bars.plain(steve))
        bars.advance(40)
        assertEquals("streak 3", bars.plain(steve))
        bars.advance(19)
        assertEquals("streak 3", bars.plain(steve))
        bars.advance(1)
        assertNull(bars.showing(steve))
    }

    @Test
    fun `a queued message waits while a message of its priority or above shows`() {
        val combat = bars.show(steve, "combat", 5.seconds, priority = 10)
        bars.queue(steve, "+1 vote", 1.seconds)
        bars.advance(60)
        assertEquals("combat", bars.plain(steve))
        combat.close()
        assertEquals("+1 vote", bars.plain(steve))
        bars.advance(20)
        assertNull(bars.showing(steve))
    }

    @Test
    fun `a queued message closed before its turn never shows`() {
        bars.queue(steve, "+1 vote", 1.seconds)
        val streak = bars.queue(steve, "streak 3", 1.seconds)
        streak.close()
        bars.advance(40)
        val plain = bars.sent(steve).map(PlainTextComponentSerializer.plainText()::serialize)
        assertEquals(listOf("+1 vote", ""), plain)
    }

    @Test
    fun `leaving drops the messages still queued`() {
        bars.queue(steve, "+1 vote", 1.seconds)
        bars.queue(steve, "streak 3", 1.seconds)
        bars.quit(steve)
        bars.advance(40)
        assertNull(bars.showing(steve))
    }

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
}
