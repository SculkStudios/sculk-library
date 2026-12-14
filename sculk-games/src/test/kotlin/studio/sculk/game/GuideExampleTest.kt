package studio.sculk.game

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.game.testing.GameTester

// The game of the minigames guide, without its Paper parts, so the flow the guide promises is played here.
class GuideExampleTest {
    private sealed interface Phase {
        data object Lobby : Phase

        data object Fighting : Phase

        data class Over(val winner: String?) : Phase
    }

    private fun GameContext<Phase, Phase>.crownTheLastOne() {
        if (players.size <= 1) transition(Phase.Over(players.firstOrNull()?.name))
    }

    private val lastOneStanding = gameSpec<Phase>("last-one-standing", Phase.Lobby) {
        players(min = 2, max = 8)
        rejoin = RejoinPolicy.Within(ticks = 30 * 20)
        state(Phase.Lobby) {
            countdown(ticks = 15 * 20, label = "Fight in", belowMinimum = BelowMinimum.Restart) { transition(Phase.Fighting) }
        }
        state(Phase.Fighting) {
            onEliminate { crownTheLastOne() }
            onLeave { _, _ -> crownTheLastOne() }
        }
        state<Phase.Over> {
            timer(ticks = 5 * 20) { end() }
        }
    }

    @Test
    fun `the last player left wins and the game ends after showing them`() {
        GameTester(lastOneStanding).use { test ->
            test.join("Alice")
            test.join("Bob")
            test.join("Carol")
            test.advanceSeconds(15)
            assertEquals(Phase.Fighting, test.state)

            test.eliminate("Bob")
            test.leave("Carol")
            assertEquals(Phase.Over("Alice"), test.state)

            test.advanceSeconds(5)
            assertTrue(test.game.isEnded)
        }
    }

    @Test
    fun `the lobby countdown starts over when a player leaves`() {
        GameTester(lastOneStanding).use { test ->
            test.join("Alice")
            test.join("Bob")
            test.advanceSeconds(10)
            test.leave("Bob")
            test.join("Bob")
            test.advanceSeconds(10)
            assertEquals(Phase.Lobby, test.state)
            assertEquals(5, test.countdown?.seconds)
        }
    }

    @Test
    fun `a player who drops out mid-fight keeps their place for thirty seconds`() {
        GameTester(lastOneStanding).use { test ->
            listOf("Alice", "Bob", "Carol").forEach(test::join)
            test.advanceSeconds(15)
            test.disconnect("Carol")
            assertEquals(3, test.game.players.size)
            test.advanceSeconds(30)
            assertEquals(listOf("Alice", "Bob"), test.game.players.map { it.name })
            assertEquals(Phase.Fighting, test.state)
        }
    }
}
