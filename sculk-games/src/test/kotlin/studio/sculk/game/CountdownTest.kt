package studio.sculk.game

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.game.testing.GameTester

class CountdownTest {
    private fun lobbyCountdown(rule: BelowMinimum<Phase>, ticks: Int = 60, min: Int = 2) = plainGame(min = min) {
        state(Phase.Lobby) {
            countdown(ticks, label = "Starting", belowMinimum = rule) { transition(Phase.Playing) }
        }
    }

    @Test
    fun `a countdown runs its block on the tick it reaches zero`() {
        GameTester(lobbyCountdown(BelowMinimum.Continue, ticks = 200)).use { test ->
            test.join("Alice")
            test.advance(199)
            assertEquals(Phase.Lobby, test.state)
            assertEquals(1, test.countdown?.remainingTicks)
            test.advance()
            assertEquals(Phase.Playing, test.state)
        }
    }

    @Test
    fun `participants see one frame per whole second, then the countdown hides`() {
        GameTester(lobbyCountdown(BelowMinimum.Continue)).use { test ->
            test.join("Alice")
            test.advanceSeconds(3)
            assertEquals(listOf(3, 2, 1, null), test.frames.map { it?.seconds })
            assertEquals("Starting", test.frames.first()?.label)
            assertEquals(Phase.Playing, test.state)
        }
    }

    @Test
    fun `a paused countdown waits for players and counts on from where it stopped`() {
        GameTester(lobbyCountdown(BelowMinimum.Pause)).use { test ->
            assertEquals(true, test.countdown?.paused)
            assertEquals(2, test.countdown?.playersNeeded)
            test.join("Alice")
            assertEquals(1, test.countdown?.playersNeeded)
            test.advance(100)
            assertEquals(60, test.countdown?.remainingTicks)
            test.join("Bob")
            assertEquals(false, test.countdown?.paused)
            test.advance(30)
            test.leave("Bob")
            test.advance(100)
            assertEquals(30, test.countdown?.remainingTicks)
            assertEquals(true, test.countdown?.paused)
            test.join("Bob")
            test.advance(29)
            assertEquals(Phase.Lobby, test.state)
            test.advance()
            assertEquals(Phase.Playing, test.state)
        }
    }

    @Test
    fun `a paused countdown tells participants how many players it waits for`() {
        GameTester(lobbyCountdown(BelowMinimum.Pause)).use { test ->
            test.join("Alice")
            test.join("Bob")
            val shown = test.frames.map { frame -> frame?.let { it.paused to it.playersNeeded } }
            assertEquals(listOf(true to 2, true to 1, false to 0), shown)
        }
    }

    @Test
    fun `a restarting countdown goes back to its full length when players drop below the minimum`() {
        GameTester(lobbyCountdown(BelowMinimum.Restart)).use { test ->
            test.join("Alice")
            test.join("Bob")
            test.advance(50)
            test.leave("Bob")
            assertEquals(60, test.countdown?.remainingTicks)
            test.join("Bob")
            test.advance(59)
            assertEquals(Phase.Lobby, test.state)
            test.advance()
            assertEquals(Phase.Playing, test.state)
        }
    }

    @Test
    fun `a cancelling countdown moves the game to its fallback state`() {
        val spec = plainGame(min = 2) {
            state(Phase.Lobby) {
                onJoin { if (game.players.size >= 2) transition(Phase.Countdown) }
            }
            state(Phase.Countdown) {
                joinable = true
                countdown(100, belowMinimum = BelowMinimum.Cancel(Phase.Lobby)) { transition(Phase.Playing) }
            }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            assertEquals(Phase.Lobby, test.state)
            test.join("Bob")
            assertEquals(Phase.Countdown, test.state)
            test.advance(40)
            test.leave("Bob")
            assertEquals(Phase.Lobby, test.state)
            assertNull(test.countdown)
            assertNull(test.frames.last())
            test.join("Bob")
            test.advance(100)
            assertEquals(Phase.Playing, test.state)
        }
    }

    @Test
    fun `a countdown that continues ignores the minimum`() {
        GameTester(lobbyCountdown(BelowMinimum.Continue, ticks = 20)).use { test ->
            test.advance(20)
            assertEquals(Phase.Playing, test.state)
        }
    }

    @Test
    fun `a countdown may wait for its own minimum rather than the game's`() {
        val spec = plainGame(min = 1) {
            state(Phase.Lobby) {
                countdown(20, minPlayers = 3) { transition(Phase.Playing) }
            }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.join("Bob")
            test.advance(40)
            assertEquals(Phase.Lobby, test.state)
            test.join("Carol")
            test.advance(20)
            assertEquals(Phase.Playing, test.state)
        }
    }

    @Test
    fun `shortening a countdown cuts it but never lengthens it`() {
        GameTester(lobbyCountdown(BelowMinimum.Continue, ticks = 600)).use { test ->
            test.game.shortenCountdown(100)
            assertEquals(100, test.countdown?.remainingTicks)
            test.game.shortenCountdown(400)
            assertEquals(100, test.countdown?.remainingTicks)
            assertEquals(listOf(30, 5), test.frames.map { it?.seconds })
            test.advance(100)
            assertEquals(Phase.Playing, test.state)
        }
    }

    @Test
    fun `an invisible timer shows participants nothing but still runs`() {
        val spec = plainGame {
            state(Phase.Lobby) { timer(40) { transition(Phase.Playing) } }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            assertEquals(40, test.countdown?.remainingTicks)
            test.advance(40)
            assertEquals(Phase.Playing, test.state)
            assertEquals(emptyList<CountdownFrame?>(), test.frames)
        }
    }

    @Test
    fun `leaving a state with a visible countdown hides it`() {
        GameTester(lobbyCountdown(BelowMinimum.Continue, ticks = 600)).use { test ->
            test.join("Alice")
            test.game.transition(Phase.Countdown)
            assertNull(test.frames.last())
            assertNull(test.countdown)
            test.advance(600)
            assertEquals(Phase.Countdown, test.state)
        }
    }

    @Test
    fun `a state accepts one timer at most`() {
        val thrown = assertThrows<IllegalStateException> {
            plainGame {
                state(Phase.Lobby) {
                    timer(20) { }
                    countdown(20) { }
                }
            }
        }
        assertTrue(thrown.message?.contains("one at most") == true)
    }
}
