package studio.sculk.game

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.game.testing.FakeVenues
import studio.sculk.game.testing.GameTester

class GamePoolTest {
    private val duel = plainGame(min = 2, max = 2) {
        state(Phase.Lobby) { onJoin { if (game.players.size == 2) transition(Phase.Playing) } }
    }

    @Test
    fun `a member queued with no game open is placed once a venue is ready`() {
        GameTester(duel).use { test ->
            val venues = FakeVenues(prepareTicks = 10)
            val pool = test.pool(venues)
            val ticket = test.enqueue(pool, "Alice")
            assertEquals(1, (ticket as QueueTicket.Waiting).position)
            test.advance(9)
            assertEquals(emptyList<Game<Phase>>(), pool.games)
            test.advanceUntil { pool.games.isNotEmpty() && pool.waiting.isEmpty() }
            val game = pool.games.single()
            assertEquals("venue-1", game.venue?.name)
            assertEquals(listOf("Alice"), game.players.map { it.name })
        }
    }

    @Test
    fun `members fill the fullest game first and a full game starts`() {
        GameTester(duel).use { test ->
            val pool = test.pool(FakeVenues(), PoolSettings(maxGames = 2, idleGames = 2))
            test.advanceUntil { pool.games.size == 2 }
            val first = test.enqueue(pool, "Alice") as QueueTicket.Placed
            val second = test.enqueue(pool, "Bob") as QueueTicket.Placed
            assertEquals(first.game, second.game)
            assertEquals(Phase.Playing, first.game.state)
        }
    }

    @Test
    fun `the pool never runs more games than its capacity and queues the rest`() {
        GameTester(duel).use { test ->
            val venues = FakeVenues(capacity = 2)
            val pool = test.pool(venues, PoolSettings(maxGames = 5))
            listOf("A", "B", "C", "D", "E", "F").forEach { test.enqueue(pool, it) }
            test.advanceUntil { pool.games.size == 2 && pool.waiting.size == 2 }
            test.advance(20)
            assertEquals(2, pool.capacity)
            assertEquals(2, venues.inUse)
            assertEquals(listOf("E", "F"), pool.waiting.map { it.name })
            assertEquals(1, pool.positionOf(test.member("E").id))
        }
    }

    @Test
    fun `an ended game gives its venue back and the queue moves into a new game`() {
        GameTester(duel).use { test ->
            val venues = FakeVenues(capacity = 1)
            val pool = test.pool(venues)
            listOf("A", "B", "C").forEach { test.enqueue(pool, it) }
            test.advanceUntil { pool.games.size == 1 && pool.waiting.size == 1 }
            pool.games.single().end()
            test.advanceUntil { venues.released.size == 1 && pool.waiting.isEmpty() }
            assertEquals(listOf("C"), pool.games.single().players.map { it.name })
            assertEquals("venue-2", pool.games.single().venue?.name)
        }
    }

    @Test
    fun `a venue that cannot be prepared is reported and the member keeps waiting`() {
        val test = GameTester(duel)
        val venues = FakeVenues().apply { refusal = SculkFailure.UnsupportedCapability("Creating worlds", "this is Folia") }
        val pool = test.pool(venues)
        test.enqueue(pool, "Alice")
        test.executor.tick()
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, pool.lastFailure)
        assertEquals(listOf("Alice"), pool.waiting.map { it.name })
        assertInstanceOf(SculkFailureException::class.java, test.failures.single())
        assertThrows<SculkFailureException> { test.close() }
    }

    @Test
    fun `a member who disconnects leaves the queue`() {
        GameTester(duel).use { test ->
            val pool = test.pool(FakeVenues(capacity = 1))
            listOf("A", "B", "C").forEach { test.enqueue(pool, it) }
            test.disconnect("C")
            assertNull(pool.positionOf(test.member("C").id))
            assertEquals(listOf("A", "B"), pool.waiting.map { it.name })
        }
    }

    @Test
    fun `a member already in a game is refused and one already waiting keeps their place`() {
        GameTester(duel).use { test ->
            val pool = test.pool(FakeVenues(prepareTicks = 5))
            test.enqueue(pool, "Alice")
            assertEquals(1, (test.enqueue(pool, "Alice") as QueueTicket.Waiting).position)
            test.join("Bob")
            assertEquals(GameRefused.Reason.ALREADY_JOINED, pool.enqueue(test.member("Bob")).refusal())
        }
    }

    @Test
    fun `closing the pool ends its games and refuses further members`() {
        GameTester(duel).use { test ->
            val pool = test.pool(FakeVenues())
            test.enqueue(pool, "Alice")
            test.advanceUntil { pool.games.isNotEmpty() }
            val game = pool.games.single()
            pool.close()
            assertTrue(game.isEnded)
            assertEquals(GameRefused.Reason.CLOSED, pool.enqueue(test.member("Bob")).refusal())
        }
    }
}
