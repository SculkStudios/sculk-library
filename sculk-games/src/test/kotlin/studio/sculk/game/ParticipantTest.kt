package studio.sculk.game

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.failureOrNull
import studio.sculk.game.testing.GameTester
import studio.sculk.game.testing.RecordingGameHost.Kind

class ParticipantTest {
    @Test
    fun `a joining player is admitted by the platform before onJoin runs`() {
        val seen = mutableListOf<String>()
        lateinit var test: GameTester<Phase>
        val spec = plainGame { onJoin { participant -> seen += "${participant.name} ${test.host.calls.map { it.kind }}" } }
        test = GameTester(spec)
        test.use {
            val alice = test.join("Alice")
            assertEquals(ParticipantRole.PLAYER, alice.role)
            assertEquals(listOf("Alice [ADMITTED]"), seen)
            assertSame(alice, test.game.participant(alice.id))
            assertSame(test.game, test.games.gameOf(alice.id))
        }
    }

    @Test
    fun `a full game refuses another player`() {
        GameTester(plainGame(max = 2)).use { test ->
            test.join("Alice")
            test.join("Bob")
            assertEquals(GameRefused.Reason.FULL, test.tryJoin("Carol").refusal())
            assertFalse(test.game.acceptsJoins)
        }
    }

    @Test
    fun `a running game refuses players but takes spectators`() {
        GameTester(plainGame()).use { test ->
            test.join("Alice")
            test.game.transition(Phase.Playing)
            assertEquals(GameRefused.Reason.IN_PROGRESS, test.tryJoin("Bob").refusal())
            val bob = test.spectate("Bob")
            assertEquals(ParticipantRole.SPECTATOR, bob.role)
            assertEquals(listOf("Alice"), test.game.players.map { it.name })
            assertEquals(listOf("Bob"), test.game.spectators.map { it.name })
        }
    }

    @Test
    fun `a spectator does not take a player's place`() {
        GameTester(plainGame(max = 1)).use { test ->
            test.spectate("Bob")
            test.join("Alice")
            assertEquals(1, test.game.players.size)
        }
    }

    @Test
    fun `a game without spectators refuses one`() {
        GameTester(plainGame { spectators = false }).use { test ->
            assertEquals(GameRefused.Reason.NO_SPECTATORS, test.game.spectate(test.member("Bob")).refusal())
        }
    }

    @Test
    fun `a member without the game's permission is refused and told which`() {
        GameTester(plainGame { permission = "games.play" }).use { test ->
            val refused = test.game.join(test.member("Guest", permissions = emptySet()))
            assertEquals(GameRefused.Reason.NOT_PERMITTED, refused.refusal())
            assertTrue(refused.failureOrNull()?.message?.contains("games.play") == true)
            assertTrue(test.game.join(test.member("Member", permissions = setOf("games.play"))) is SculkResult.Success)
        }
    }

    @Test
    fun `an admit rule turns members away in its own words`() {
        GameTester(plainGame { admit { member -> if (member.name == "Mallory") "Mallory is banned" else null } }).use { test ->
            val refused = test.tryJoin("Mallory")
            assertEquals(GameRefused.Reason.NOT_PERMITTED, refused.refusal())
            assertEquals("test-1 refused Mallory: Mallory is banned.", refused.failureOrNull()?.message)
            test.join("Alice")
        }
    }

    @Test
    fun `a member in one game cannot join another game of the same service`() {
        GameTester(plainGame()).use { test ->
            test.join("Alice")
            val other = test.games.start(plainGame())
            assertEquals(GameRefused.Reason.ALREADY_JOINED, other.join(test.member("Alice")).refusal())
            assertEquals(GameRefused.Reason.ALREADY_JOINED, test.tryJoin("Alice").refusal())
        }
    }

    @Test
    fun `leaving releases the participant, runs onLeave and closes their scope`() {
        val left = mutableListOf<Pair<String, LeaveReason>>()
        GameTester(plainGame { onLeave { participant, reason -> left += participant.name to reason } }).use { test ->
            val alice = test.join("Alice")
            assertTrue(test.leave("Alice", LeaveReason.KICKED))
            assertEquals(listOf("Alice" to LeaveReason.KICKED), left)
            assertTrue(alice.scope.isClosed)
            assertEquals(LeaveReason.KICKED, test.host.calls(Kind.RELEASED).single().reason)
            assertNull(test.games.gameOf(alice.id))
            assertFalse(test.leave("Alice"))
        }
    }

    @Test
    fun `elimination makes a player a spectator and runs onEliminate`() {
        val eliminated = mutableListOf<String>()
        val spec = plainGame {
            state(Phase.Playing) {
                onEliminate { participant ->
                    eliminated += participant.name
                    if (game.players.size <= 1) transition(Phase.Ending(game.players.firstOrNull()?.name))
                }
            }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.join("Bob")
            test.game.transition(Phase.Playing)
            assertTrue(test.eliminate("Bob"))
            assertEquals(Phase.Ending("Alice"), test.state)
            val bob = test.participant("Bob")
            assertTrue(bob.isEliminated)
            assertEquals(ParticipantRole.SPECTATOR, bob.role)
            assertEquals(listOf("Bob"), eliminated)
            assertEquals(listOf("Bob"), test.host.calls(Kind.ROLE_CHANGED).map { it.member })
            assertFalse(test.eliminate("Bob"))
        }
    }

    @Test
    fun `a player who disconnects from a lobby leaves at once`() {
        GameTester(plainGame { rejoin = RejoinPolicy.UntilEnd }).use { test ->
            test.join("Alice")
            test.disconnect("Alice")
            assertEquals(LeaveReason.DISCONNECTED, test.host.calls(Kind.RELEASED).single().reason)
            assertNull(test.game.participant(test.member("Alice").id))
        }
    }

    @Test
    fun `a player who disconnects during play keeps their place and gets it back within the window`() {
        val events = mutableListOf<String>()
        val spec = plainGame {
            rejoin = RejoinPolicy.Within(200)
            onDisconnect { events += "gone ${it.name}" }
            onRejoin { events += "back ${it.name}" }
        }
        GameTester(spec).use { test ->
            val alice = test.join("Alice")
            test.join("Bob")
            test.game.transition(Phase.Playing)
            test.disconnect("Alice")
            assertFalse(alice.isConnected)
            assertEquals(2, test.game.players.size)
            test.advance(150)
            assertSame(test.game, test.reconnect("Alice"))
            assertTrue(alice.isConnected)
            test.advance(100)
            assertSame(alice, test.game.participant(alice.id))
            assertEquals(listOf("gone Alice", "back Alice"), events)
            val aliceCalls = test.host.calls.filter { it.member == "Alice" }.map { it.kind }
            assertEquals(listOf(Kind.DISCONNECTED, Kind.RECONNECTED), aliceCalls.drop(1))
        }
    }

    @Test
    fun `a kept place is given up when the rejoin window runs out`() {
        GameTester(plainGame { rejoin = RejoinPolicy.Within(100) }).use { test ->
            val alice = test.join("Alice")
            test.join("Bob")
            test.game.transition(Phase.Playing)
            test.disconnect("Alice")
            test.advance(100)
            assertNull(test.game.participant(alice.id))
            assertTrue(alice.scope.isClosed)
            assertNull(test.reconnect("Alice"))
            assertEquals(LeaveReason.DISCONNECTED, test.host.calls(Kind.RELEASED).single().reason)
        }
    }

    @Test
    fun `a game that keeps no places lets a disconnecting player go`() {
        GameTester(plainGame()).use { test ->
            test.join("Alice")
            test.join("Bob")
            test.game.transition(Phase.Playing)
            test.disconnect("Alice")
            assertEquals(listOf("Bob"), test.game.players.map { it.name })
        }
    }

    @Test
    fun `a disconnected player still counts toward the players but not toward a countdown's minimum`() {
        val spec = plainGame(min = 2) {
            rejoin = RejoinPolicy.UntilEnd
            state(Phase.Playing) { countdown(100) { transition(Phase.Ending(null)) } }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.join("Bob")
            test.game.transition(Phase.Playing)
            test.disconnect("Bob")
            assertEquals(2, test.game.players.size)
            assertEquals(true, test.countdown?.paused)
            test.reconnect("Bob")
            assertEquals(false, test.countdown?.paused)
        }
    }

    @Test
    fun `game and participant data are made once per key and shared`() {
        val kills = GameKey("kills") { mutableListOf<String>() }
        GameTester(plainGame()).use { test ->
            val alice = test.join("Alice")
            alice.data(kills) += "Bob"
            assertEquals(listOf("Bob"), alice.data(kills))
            test.game.data(kills) += "Carol"
            assertEquals(listOf("Carol"), test.game.data(kills))
            assertEquals(3, alice.addScore(3))
            assertEquals(3, alice.score)
        }
    }

    @Test
    fun `a returning player's participant shows the member they came back as, through a rejoin and through a join`() {
        val returns = mapOf<String, (GameTester<Phase>, GameMember) -> Unit>(
            "rejoin" to { test, member -> test.games.reconnected(member) },
            "join" to { test, member -> test.game.join(member) },
        )
        returns.forEach { (name, comeBack) ->
            val seen = mutableListOf<Pair<GameMember, String>>()
            val spec = plainGame {
                rejoin = RejoinPolicy.UntilEnd
                onRejoin { seen += it.member to it.name }
            }
            GameTester(spec).use { test ->
                val alice = test.join("Alice")
                test.game.transition(Phase.Playing)
                test.disconnect("Alice")
                val renamed = GameMember.of(alice.id, "Alicia")
                comeBack(test, renamed)
                assertSame(renamed, seen.single().first, name)
                assertEquals("Alicia", seen.single().second, name)
                assertSame(alice, test.game.participant(alice.id))
                assertSame(renamed, alice.member)
                assertFalse(alice.scope.isClosed)
            }
        }
    }

    @Test
    fun `another game admits a member only after the platform heard of their release`() {
        val attempts = mutableListOf<GameRefused.Reason?>()
        GameTester(plainGame()).use { test ->
            lateinit var next: Game<Phase>
            val platform = object : GameHost by test.host {
                override fun released(game: Game<*>, participant: GameParticipant, reason: LeaveReason) {
                    attempts += next.join(participant.member).refusal()
                }
            }
            val games = Games(test.scope, platform)
            next = games.start(plainGame())
            val alice = test.member("Alice")
            val left = games.start(plainGame()).also { it.join(alice) }
            left.leave(alice.id)
            val ended = games.start(plainGame()).also { it.join(alice) }
            ended.end()
            assertEquals(listOf(GameRefused.Reason.ALREADY_JOINED, GameRefused.Reason.ALREADY_JOINED), attempts.toList())
            assertNull(next.join(alice).refusal())
        }
    }

    @Test
    fun `a member being released from a game joins neither it nor another until that is done, and then one at most`() {
        val attempts = mutableListOf<GameRefused.Reason?>()
        GameTester(plainGame()).use { test ->
            val platform = object : GameHost by test.host {
                override fun released(game: Game<*>, participant: GameParticipant, reason: LeaveReason) {
                    attempts += game.join(participant.member).refusal()
                }
            }
            val games = Games(test.scope, platform)
            val (left, next) = List(2) { games.start(plainGame()) }
            val alice = test.member("Alice")
            left.join(alice)
            left.leave(alice.id)
            assertEquals(listOf<GameRefused.Reason?>(GameRefused.Reason.ALREADY_JOINED), attempts.toList())
            assertNull(next.join(alice).refusal())
            assertEquals(emptyList<GameParticipant>(), left.participants)
            assertSame(next, games.gameOf(alice.id))
        }
    }
}
