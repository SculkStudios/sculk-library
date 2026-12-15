package studio.sculk.game

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.SculkScope
import studio.sculk.game.testing.GameTester
import studio.sculk.game.testing.RecordingGameHost
import studio.sculk.task.repeating

class GameStateTest {
    @Test
    fun `a game starts in its initial state and runs onStart before the state's onEnter`() {
        val order = mutableListOf<String>()
        val spec = plainGame {
            onStart { order += "start in $state" }
            state(Phase.Lobby) { onEnter { order += "enter $state" } }
        }
        GameTester(spec).use { test ->
            assertEquals(Phase.Lobby, test.state)
            assertEquals(listOf("start in Lobby", "enter Lobby"), order)
        }
    }

    @Test
    fun `a transition runs the old state's onExit before the new state's onEnter`() {
        val order = mutableListOf<String>()
        val spec = plainGame {
            state(Phase.Lobby) { onExit { order += "exit lobby" } }
            state(Phase.Playing) { onEnter { order += "enter playing" } }
        }
        GameTester(spec).use { test ->
            test.game.transition(Phase.Playing)
            assertEquals(Phase.Playing, test.state)
            assertEquals(listOf("exit lobby", "enter playing"), order)
        }
    }

    @Test
    fun `everything a state starts ends when the state is left`() {
        var runs = 0
        var lobbyScope: SculkScope? = null
        val spec = plainGame {
            state(Phase.Lobby) {
                onEnter {
                    lobbyScope = scope
                    scope.repeating(1) { runs++ }
                }
            }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.advance(5)
            assertEquals(5, runs)
            test.game.transition(Phase.Playing)
            test.advance(5)
            assertEquals(5, runs)
            assertTrue(lobbyScope?.isClosed == true)
            assertFalse(test.game.scope.isClosed)
        }
    }

    @Test
    fun `a transition asked for inside a handler happens after the handler returns`() {
        val order = mutableListOf<String>()
        val spec = plainGame {
            state(Phase.Lobby) {
                onEnter {
                    transition(Phase.Playing)
                    order += "lobby handler finished in ${game.state}"
                }
            }
            state(Phase.Playing) { onEnter { order += "entered playing" } }
        }
        GameTester(spec).use { test ->
            assertEquals(Phase.Playing, test.state)
            assertEquals(listOf("lobby handler finished in Lobby", "entered playing"), order)
        }
    }

    @Test
    fun `a transition asked for by after, every or a timer waits until that handler returns`() {
        val triggers = mapOf<String, StateBuilder<Phase, Phase.Lobby>.(GameContext<Phase, Phase>.() -> Unit) -> Unit>(
            "after" to { leave -> onEnter { after(1) { leave() } } },
            "every" to { leave -> every(1) { leave() } },
            "timer" to { leave -> timer(1) { leave() } },
        )
        triggers.forEach { (name, trigger) ->
            val order = mutableListOf<String>()
            val spec = plainGame {
                state(Phase.Lobby) {
                    trigger {
                        order += "before"
                        transition(Phase.Playing)
                        order += "after, scope closed: ${scope.isClosed}, in ${game.state}"
                    }
                    onExit { order += "exit" }
                }
                state(Phase.Playing) { onEnter { order += "enter" } }
            }
            GameTester(spec).use { test ->
                test.join("Alice")
                test.advance(2)
                assertEquals(listOf("before", "after, scope closed: false, in Lobby", "exit", "enter"), order, name)
            }
        }
    }

    @Test
    fun `a state that carries data is matched by its type and its handlers see the value`() {
        var announced: String? = null
        val spec = plainGame {
            state<Phase.Ending> { onEnter { announced = state.winner } }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.game.transition(Phase.Ending("Alice"))
            assertEquals("Alice", announced)
            assertEquals(Phase.Ending("Alice"), test.state)
        }
    }

    @Test
    fun `a block for one value wins over a block for its type`() {
        val seen = mutableListOf<String>()
        val spec = plainGame {
            state<Phase.Ending> { onEnter { seen += "type" } }
            state(Phase.Ending(null)) { onEnter { seen += "value" } }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.game.transition(Phase.Ending(null))
            test.game.transition(Phase.Ending("Alice"))
            assertEquals(listOf("value", "type"), seen)
        }
    }

    @Test
    fun `a handler that throws is reported to the tester and the game keeps running`() {
        val spec = plainGame {
            state(Phase.Playing) { onEnter { error("broken handler") } }
            state(Phase.Ending(null)) { onEnter { } }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.game.transition(Phase.Playing)
            val thrown = assertThrows(IllegalStateException::class.java) { test.advance() }
            assertEquals("broken handler", thrown.message)
            assertEquals(Phase.Playing, test.state)
            test.game.transition(Phase.Ending(null))
            assertEquals(Phase.Ending(null), test.state)
        }
    }

    @Test
    fun `every runs on its period while the state lasts and stops after it`() {
        var runs = 0
        val spec = plainGame {
            state(Phase.Lobby) { every(10) { runs++ } }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.advance(9)
            assertEquals(0, runs)
            test.advance(21)
            assertEquals(3, runs)
            test.game.transition(Phase.Playing)
            test.advance(50)
            assertEquals(3, runs)
        }
    }

    @Test
    fun `after runs once its ticks pass, unless the state was left first`() {
        val fired = mutableListOf<Phase>()
        val spec = plainGame {
            state(Phase.Lobby) { onEnter { after(20) { fired += state } } }
            state(Phase.Playing) { onEnter { after(20) { fired += state } } }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.advance(10)
            test.game.transition(Phase.Playing)
            test.advance(30)
            assertEquals(listOf<Phase>(Phase.Playing), fired)
        }
    }

    @Test
    fun `ending the game runs onEnd with everyone present, then releases them and closes its scope`() {
        var presentAtEnd = emptyList<String>()
        val spec = plainGame { onEnd { presentAtEnd = game.participants.map { it.name } } }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.spectate("Bob")
            test.game.end()
            assertEquals(listOf("Alice", "Bob"), presentAtEnd)
            assertTrue(test.game.isEnded)
            assertTrue(test.game.scope.isClosed)
            assertEquals(emptyList<GameParticipant>(), test.game.participants)
            assertEquals(
                listOf(LeaveReason.GAME_ENDED, LeaveReason.GAME_ENDED),
                test.host.calls(RecordingGameHost.Kind.RELEASED).map { it.reason },
            )
            assertEquals(null, test.games.gameOf(test.member("Alice").id))
        }
    }

    @Test
    fun `closing the scope a game belongs to ends it and releases its participants`() {
        val test = GameTester(plainGame())
        test.join("Alice")
        val game = test.game
        test.close()
        assertTrue(game.isEnded)
        assertEquals(listOf("Alice"), test.host.calls(RecordingGameHost.Kind.RELEASED).map { it.member })
    }

    @Test
    fun `a running game whose last player leaves ends by itself`() {
        GameTester(plainGame()).use { test ->
            test.join("Alice")
            test.game.transition(Phase.Playing)
            test.leave("Alice")
            assertTrue(test.game.isEnded)
        }
    }

    @Test
    fun `a lobby stays open with nobody in it`() {
        GameTester(plainGame()).use { test ->
            test.join("Alice")
            test.leave("Alice")
            assertFalse(test.game.isEnded)
        }
    }

    @Test
    fun `a transition once the game has ended is ignored`() {
        GameTester(plainGame()).use { test ->
            test.game.end()
            test.game.transition(Phase.Playing)
            assertEquals(Phase.Lobby, test.state)
        }
    }
}
