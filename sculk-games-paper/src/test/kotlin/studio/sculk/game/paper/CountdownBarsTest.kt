package studio.sculk.game.paper

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import studio.sculk.game.CountdownFrame
import studio.sculk.presentation.BarViewers
import studio.sculk.presentation.SharedBossBar
import studio.sculk.presentation.testing.FakeBossBars
import java.lang.reflect.Proxy
import java.util.UUID

/** A game's countdown is one shared bar for its connected participants, which presentation keeps consistent on Folia. */
class CountdownBarsTest {
    private val bossBars = FakeBossBars()
    private val bars = CountdownBars(CountdownDisplay()) { bossBars }
    private val game = Any()
    private val steve = player("Steve")
    private val alex = player("Alex")

    @Test
    fun `the first frame opens one bar for the participants online and later frames change that bar`() {
        bars.show(game, frame(remaining = 200), values(10)) { listOf(steve, alex) }
        bars.show(game, frame(remaining = 100), values(5)) { listOf(steve, alex) }

        val bar = bossBars.bars.single()
        assertEquals(BarViewers.Chosen, bar.audience)
        assertEquals(setOf(steve.uniqueId, alex.uniqueId), bar.viewers)
        assertEquals("Starting in 5s", plain(bar))
        assertEquals(0.5f, bar.progress)
    }

    @Test
    fun `a paused countdown turns the bar to its waiting colour and text`() {
        bars.show(game, frame(remaining = 200), values(10)) { listOf(steve) }
        bars.show(game, frame(remaining = 200, paused = true, needed = 2), values(10, needed = 2)) { listOf(steve) }

        val bar = bossBars.bars.single()
        assertEquals(BossBar.Color.YELLOW, bar.color)
        assertEquals("Waiting for 2 more player(s)", plain(bar))
    }

    @Test
    fun `players who join, leave or return mid-countdown are added and removed, and the end takes the bar down`() {
        bars.show(game, frame(remaining = 200), values(10)) { listOf(steve) }
        val bar = bossBars.bars.single()

        bars.add(game, alex)
        bars.remove(game, steve)
        assertEquals(setOf(alex.uniqueId), bar.viewers)

        bars.end(game)
        assertFalse(bar.isOpen)
        bars.add(game, steve)
        assertEquals(1, bossBars.bars.size)
    }

    private fun frame(remaining: Int, paused: Boolean = false, needed: Int = 0) =
        CountdownFrame("", remainingTicks = remaining, totalTicks = 200, paused = paused, playersNeeded = needed)

    private fun values(seconds: Int, needed: Int = 0): Map<String, Any> =
        mapOf("label" to "Starting in", "seconds" to seconds, "needed" to needed)

    private fun plain(bar: SharedBossBar) = PlainTextComponentSerializer.plainText().serialize(bar.title)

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
