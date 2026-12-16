package studio.sculk.game

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.game.testing.FakeVenues
import studio.sculk.game.testing.GameTester
import studio.sculk.game.testing.RecordingGameHost
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException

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

    @Test
    fun `a game changing on the global tick and a member joining from another region never wait for each other`() {
        val gameChanging = CountDownLatch(1)
        val memberJoining = CountDownLatch(1)
        val armed = AtomicInteger()
        val spec = plainGame {
            admit {
                if (armed.get() > 0) {
                    memberJoining.countDown()
                    gameChanging.await(WAIT_SECONDS, TimeUnit.SECONDS)
                }
                null
            }
            state(Phase.Countdown) {
                joinable = true
                onEnter {
                    gameChanging.countDown()
                    memberJoining.await(WAIT_SECONDS, TimeUnit.SECONDS)
                }
            }
        }
        GameTester(spec).use { test ->
            val pool = test.pool(FakeVenues(), PoolSettings(idleGames = 1))
            test.advanceUntil { pool.games.isNotEmpty() }
            test.advance(5)
            val game = pool.games.single()
            armed.set(1)
            val ticket = AtomicReference<SculkResult<QueueTicket<Phase>>>()
            val region = thread(isDaemon = true) { ticket.set(pool.enqueue(test.member("Alice"))) }
            val global = thread(isDaemon = true) { test.onGlobal { game.transition(Phase.Countdown) } }
            region.join(JOIN_MILLIS)
            global.join(JOIN_MILLIS)
            assertTrue(!region.isAlive && !global.isAlive, "the region and the global tick wait for each other")
            test.advance(3)
            assertInstanceOf(SculkResult.Success::class.java, ticket.get())
            assertEquals(listOf("Alice"), pool.games.flatMap { it.players }.map { it.name })
            assertTrue(pool.waiting.isEmpty())
        }
    }

    @Test
    fun `a member queued on the global tick waits at a place from one up and is placed on a later tick`() {
        GameTester(plainGame()).use { test ->
            val pool = test.pool(FakeVenues(capacity = 1))
            var ticket: QueueTicket<Phase>? = null
            var placedAlready: Game<*>? = null
            test.onGlobal {
                ticket = test.enqueue(pool, "Alice")
                placedAlready = test.games.gameOf(test.member("Alice").id)
            }
            assertEquals(1, (ticket as QueueTicket.Waiting).position)
            assertNull(placedAlready)
            test.advanceUntil(maxTicks = 5) { pool.waiting.isEmpty() }
            assertEquals(listOf("Alice"), pool.games.single().players.map { it.name })
        }
    }

    @Test
    fun `a member a game's handler queues is placed once the handler's game is free`() {
        lateinit var pool: GamePool<Phase>
        val tickets = mutableListOf<QueueTicket<Phase>>()
        val spec = plainGame {
            onLeave { participant, _ -> tickets += (pool.enqueue(participant.member) as SculkResult.Success).value }
        }
        GameTester(spec).use { test ->
            pool = test.pool(FakeVenues(), PoolSettings(idleGames = 1))
            test.advanceUntil { pool.games.isNotEmpty() }
            val game = (test.enqueue(pool, "Alice") as QueueTicket.Placed).game
            game.leave(test.member("Alice").id)
            assertEquals(1, (tickets.single() as QueueTicket.Waiting).position)
            test.advance(2)
            assertEquals(listOf("Alice"), pool.games.flatMap { it.players }.map { it.name })
        }
    }

    @Test
    fun `members already waiting are placed before one who queues as a place comes free`() {
        GameTester(plainGame(max = 1)).use { test ->
            val pool = test.pool(FakeVenues(capacity = 1))
            listOf("Alice", "Bob").forEach { test.enqueue(pool, it) }
            test.advanceUntil { pool.waiting.size == 1 }
            pool.games.single().leave(test.member("Alice").id)
            assertEquals(2, (test.enqueue(pool, "Carol") as QueueTicket.Waiting).position)
            test.advance(2)
            assertEquals(listOf("Bob"), pool.games.single().players.map { it.name })
        }
    }

    @Test
    fun `a member taken out of the queue while being placed does not stay in the game`() {
        lateinit var pool: GamePool<Phase>
        val spec = plainGame { onJoin { participant -> pool.dequeue(participant.id) } }
        GameTester(spec).use { test ->
            pool = test.pool(FakeVenues())
            test.enqueue(pool, "Alice")
            test.advanceUntil { pool.waiting.isEmpty() }
            assertTrue(pool.games.single().players.isEmpty())
            assertNull(test.games.gameOf(test.member("Alice").id))
        }
    }

    @Test
    fun `a member who queues again while being placed keeps the new place, and the next in line is placed`() {
        lateinit var pool: GamePool<Phase>
        val first = GameMember.of(UUID(0, 1), "Alice")
        val again = GameMember.of(first.id, "Alice")
        var armed = true
        val spec = plainGame(max = 1) {
            admit { member ->
                // Only once a game is open, so on the way into it rather than as they queue.
                if (armed && member === first && pool.games.isNotEmpty()) {
                    armed = false
                    pool.dequeue(first.id)
                    pool.enqueue(again)
                }
                null
            }
        }
        GameTester(spec).use { test ->
            pool = test.pool(FakeVenues(capacity = 1))
            pool.enqueue(first)
            test.enqueue(pool, "Bob")
            test.advance(5)
            assertFalse(armed)
            assertEquals(listOf("Bob"), pool.games.single().players.map { it.name })
            assertSame(again, pool.waiting.single())
        }
    }

    @Test
    fun `a member who joins again by themselves while being placed stays in the game`() {
        lateinit var pool: GamePool<Phase>
        val first = GameMember.of(UUID(0, 1), "Alice")
        val again = GameMember.of(first.id, "Alice")
        var armed = true
        val spec = plainGame {
            onJoin {
                if (armed) {
                    armed = false
                    pool.dequeue(first.id)
                    game.leave(first.id)
                    game.join(again)
                }
            }
        }
        GameTester(spec).use { test ->
            pool = test.pool(FakeVenues())
            pool.enqueue(first)
            test.advanceUntil { pool.games.isNotEmpty() && !armed }
            assertSame(again, pool.games.single().players.single().member)
            assertTrue(pool.waiting.isEmpty())
        }
    }

    @Test
    fun `a game whose start fails releases who had joined, and its venue is given back once for the next game`() {
        lateinit var test: GameTester<Phase>
        var starts = 0
        val spec = plainGame {
            onStart {
                if (starts++ == 0) {
                    game.join(test.member("Alice"))
                    throw NoClassDefFoundError("a class the handler needs")
                }
            }
        }
        test = GameTester(spec)
        val venues = FakeVenues(capacity = 1)
        val pool = test.pool(venues, PoolSettings(maxGames = 1))
        pool.enqueue(test.member("Bob"))
        test.executor.tick(5)
        assertInstanceOf(SculkFailureException::class.java, test.failures.single())
        assertEquals(emptyList<Game<*>>(), test.games.running)
        assertEquals(emptyList<Game<Phase>>(), pool.games)
        assertNull(test.games.gameOf(test.member("Alice").id))
        assertEquals(listOf("Alice"), test.host.calls(RecordingGameHost.Kind.RELEASED).map { it.member })
        assertEquals(listOf("venue-1"), venues.released.map { it.name })

        pool.enqueue(test.member("Carol"))
        test.executor.tick(5)
        assertEquals(listOf("Bob", "Carol"), pool.games.single().players.map { it.name })
        assertEquals(1, venues.inUse)
        assertThrows<SculkFailureException> { test.close() }
    }

    @Test
    fun `a handler that throws a cancellation is reported, and its game runs on with its players and its venue`() {
        lateinit var test: GameTester<Phase>
        val spec = plainGame {
            onStart {
                game.join(test.member("Alice"))
                throw CancellationException("read from a cancelled future")
            }
        }
        test = GameTester(spec)
        val venues = FakeVenues(capacity = 1)
        val pool = test.pool(venues, PoolSettings(maxGames = 1, idleGames = 1))
        test.executor.tick(5)
        assertInstanceOf(CancellationException::class.java, test.failures.single())
        val game = pool.games.single()
        assertEquals(listOf("Alice"), game.players.map { it.name })
        assertEquals(1, venues.inUse)

        pool.close()
        test.executor.tick(5)
        assertTrue(game.isEnded)
        assertNull(test.games.gameOf(test.member("Alice").id))
        assertEquals(listOf("venue-1"), venues.released.map { it.name })
        assertThrows<CancellationException> { test.close() }
    }

    @Test
    fun `a venue is given back though its pool closes before the next tick, and another pool can use it`() {
        GameTester(duel).use { test ->
            val venues = FakeVenues(capacity = 1)
            val first = test.pool(venues, PoolSettings(idleGames = 1))
            test.advanceUntil { first.games.isNotEmpty() }
            first.games.single().end()
            first.close()
            test.advance(2)
            assertEquals(listOf("venue-1"), venues.released.map { it.name })
            val second = test.pool(venues, PoolSettings(idleGames = 1))
            test.advanceUntil(maxTicks = 5) { second.games.isNotEmpty() }
            assertEquals("venue-2", second.games.single().venue?.name)
        }
    }

    @Test
    fun `a venue still being prepared as its pool closes is given back once it is ready`() {
        GameTester(duel).use { test ->
            val venues = FakeVenues(capacity = 1, prepareTicks = 10)
            val pool = test.pool(venues, PoolSettings(idleGames = 1))
            test.advance(5)
            pool.close()
            test.advance(10)
            assertEquals(1, venues.acquired.size)
            assertEquals(0, venues.inUse)
        }
    }

    @Test
    fun `an ended game's venue counts as used until it is given back`() {
        GameTester(duel).use { test ->
            val venues = FakeVenues(capacity = 1)
            val pool = test.pool(venues, PoolSettings(idleGames = 1))
            test.advanceUntil { pool.games.isNotEmpty() }
            listOf("A", "B", "C").forEach { test.enqueue(pool, it) }
            pool.games.single().end()
            test.advanceUntil(maxTicks = 10) { pool.games.isNotEmpty() && pool.waiting.isEmpty() }
            assertNull(pool.lastFailure)
            assertEquals(listOf("venue-2"), pool.games.map { it.venue?.name })
        }
    }

    @Test
    fun `a game that ends while it starts gives its venue back once`() {
        val started = AtomicInteger()
        val spec = plainGame { state(Phase.Lobby) { onEnter { if (started.getAndIncrement() == 0) end() } } }
        GameTester(spec).use { test ->
            val venues = FakeVenues(capacity = 1)
            val pool = test.pool(venues, PoolSettings(idleGames = 1))
            test.advanceUntil(maxTicks = 10) { pool.games.isNotEmpty() }
            assertEquals(listOf("venue-1"), venues.released.map { it.name })
        }
    }

    @Test
    fun `a listener registered while the game ends on another thread runs exactly once, after everyone was released`() {
        GameTester(plainGame()).use { test ->
            repeat(RACES) { round ->
                val game = test.games.start(plainGame())
                game.join(test.member("Alice"))
                val runs = AtomicInteger()
                val present = AtomicInteger()
                val go = CountDownLatch(1)
                val ending = thread {
                    go.await()
                    game.end()
                }
                go.countDown()
                game.whenEnded {
                    runs.incrementAndGet()
                    present.addAndGet(game.participants.size)
                }
                ending.join()
                assertEquals(1 to 0, runs.get() to present.get(), "round $round")
            }
        }
    }

    // Runs the block inside a tick that owns the global context, where work launched for it starts inline.
    private fun GameTester<*>.onGlobal(block: () -> Unit) {
        executor.schedule(
            ExecutionContext.Global,
            1,
            object : SculkExecutor.Work {
                override fun run() = block()

                override fun retired() = Unit
            },
        )
        executor.tick()
    }

    private companion object {
        const val WAIT_SECONDS = 2L
        const val JOIN_MILLIS = 10_000L
        const val RACES = 500
    }
}
