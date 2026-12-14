package studio.sculk.game

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.event.listen
import studio.sculk.game.testing.GameTester

class GameTesterTest {
    class Scored(val player: String)

    private val scoring = plainGame {
        state(Phase.Playing) {
            onEnter {
                events.listen<Scored> { scored -> game.participants.first { it.name == scored.player }.addScore(1) }
            }
        }
    }

    @Test
    fun `events fired at a game reach the listeners of its current state only while it lasts`() {
        GameTester(scoring).use { test ->
            val alice = test.join("Alice")
            test.fire(Scored("Alice"))
            assertEquals(0, alice.score)
            test.game.transition(Phase.Playing)
            test.fire(Scored("Alice"))
            test.fire(Scored("Alice"))
            assertEquals(2, alice.score)
            test.game.transition(Phase.Ending(null))
            test.fire(Scored("Alice"))
            assertEquals(2, alice.score)
        }
    }

    @Test
    fun `the same name is the same member every time and different names differ`() {
        GameTester(plainGame()).use { test ->
            assertEquals(test.member("Alice").id, test.member("Alice").id)
            assertNotEquals(test.member("Alice").id, test.member("Bob").id)
        }
    }

    @Test
    fun `a refused join fails the test with the game's reason`() {
        GameTester(plainGame(max = 1)).use { test ->
            test.join("Alice")
            val thrown = assertThrows<AssertionError> { test.join("Bob") }
            assertEquals(
                "Expected to join test, but: test-1 refused Bob: it is full. Wait for a free place, or join another game.",
                thrown.message,
            )
        }
    }

    @Test
    fun `waiting for a condition that never holds fails with the game's state`() {
        GameTester(plainGame()).use { test ->
            val thrown = assertThrows<AssertionError> { test.advanceUntil(maxTicks = 5) { false } }
            assertEquals("The condition did not hold within 5 ticks; test-1 is in Lobby.", thrown.message)
        }
    }
}
