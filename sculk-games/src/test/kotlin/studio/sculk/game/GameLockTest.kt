package studio.sculk.game

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.event.EventPriority
import studio.sculk.event.listen
import studio.sculk.failureOrNull
import studio.sculk.game.testing.FakeVenues
import studio.sculk.game.testing.GameTester
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Games changed from several threads at once, each held at one step by a latch, and games that change each
 * other. Each test has a thread of its own, as a deadlock would otherwise hold up closing the tester too.
 */
@Timeout(60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class GameLockTest {
    private class Hit {
        var absorbed = false
    }

    private fun CountDownLatch.reached() = assertTrue(await(WAIT_SECONDS, TimeUnit.SECONDS), "a step of another thread was never reached")

    /** Waits for the other party to arrive as well. */
    private fun CountDownLatch.meet() {
        countDown()
        reached()
    }

    // Daemons, so threads that wait for each other fail the test instead of keeping the JVM alive.
    private fun together(vararg actions: () -> Unit) {
        val failures = CopyOnWriteArrayList<Throwable>()
        val threads = actions.map { action ->
            thread(isDaemon = true) {
                try {
                    action()
                } catch (failure: Throwable) {
                    failures += failure
                }
            }
        }
        threads.forEach { it.join(JOIN_MILLIS) }
        assertTrue(threads.none(Thread::isAlive), "threads changing games wait for each other")
        assertEquals(emptyList<Throwable>(), failures.toList())
    }

    @Test
    fun `an ending game stays listed and keeps its venue until everyone was released`() {
        val releasing = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        GameTester(plainGame()).use { test ->
            val platform = object : GameHost by test.host {
                override fun released(game: Game<*>, participant: GameParticipant, reason: LeaveReason) {
                    releasing.countDown()
                    proceed.reached()
                }
            }
            val games = Games(test.scope, platform)
            val venues = FakeVenues(capacity = 1)
            val pool = games.pool(plainGame(), venues, PoolSettings(idleGames = 1))
            test.advance(5)
            val game = pool.games.single()
            game.join(test.member("Alice"))
            val ending = thread(isDaemon = true) { game.end() }
            releasing.reached()
            val using = thread(isDaemon = true) { game.leave(test.member("Nobody").id) }
            test.advance(5)
            assertTrue(game.isEnded)
            assertEquals(listOf<Game<*>>(game), games.running)
            assertEquals(emptyList<GameVenue>(), venues.released)
            proceed.countDown()
            listOf(ending, using).forEach { it.join(JOIN_MILLIS) }
            test.advance(5)
            assertFalse(game in games.running)
            assertEquals(listOf("venue-1"), venues.released.map { it.name })
        }
    }

    @Test
    fun `handlers of two pools' games can close each other's pool`() {
        val both = CountDownLatch(2)
        val others = mutableMapOf<String, GamePool<Phase>>()
        val spec = plainGame {
            state(Phase.Playing) {
                onEnter {
                    both.meet()
                    others.getValue(game.venue?.name.orEmpty()).close()
                }
            }
        }
        GameTester(spec).use { test ->
            val (first, second) = listOf("first", "second").map { name ->
                val venues = object : GameVenues {
                    override suspend fun acquire(): SculkResult<GameVenue> = SculkResult.success(FakeVenues.FakeVenue(name))

                    override suspend fun release(venue: GameVenue) = Unit
                }
                test.pool(venues, PoolSettings(maxGames = 1, idleGames = 1))
            }
            others += mapOf("first" to second, "second" to first)
            test.advanceUntil { first.games.size == 1 && second.games.size == 1 }
            val (left, right) = first.games + second.games
            together({ left.transition(Phase.Playing) }, { right.transition(Phase.Playing) })
            assertTrue(left.isEnded && right.isEnded)
            assertTrue(first.scope.isClosed && second.scope.isClosed)
        }
    }

    @Test
    fun `a pool closed by its own game's handler refuses members at once and ends the game after the handler`() {
        val seen = mutableListOf<Any?>()
        lateinit var pool: GamePool<Phase>
        lateinit var test: GameTester<Phase>
        val spec = plainGame {
            state(Phase.Playing) {
                onEnter {
                    pool.close()
                    seen += pool.enqueue(test.member("Bob")).refusal()
                    seen += "handler done, ended: ${game.isEnded}"
                }
            }
            onEnd { seen += "end" }
        }
        test = GameTester(spec)
        test.use {
            pool = test.pool(FakeVenues(), PoolSettings(idleGames = 1))
            test.advanceUntil { pool.games.isNotEmpty() }
            val game = pool.games.single()
            game.transition(Phase.Playing)
            assertEquals(listOf(GameRefused.Reason.CLOSED, "handler done, ended: false", "end"), seen)
            assertTrue(game.isEnded)
        }
    }

    @Test
    fun `handlers of two games that change each other never wait, and the changes follow in the order asked`() {
        val inside = CountDownLatch(2)
        val asked = CountDownLatch(2)
        val order = CopyOnWriteArrayList<String>()
        val answers = AtomicReference<List<Any?>>()
        lateinit var left: Game<Phase>
        lateinit var right: Game<Phase>
        lateinit var test: GameTester<Phase>
        val leftSpec = plainGame {
            state(Phase.Playing) {
                onEnter {
                    inside.meet()
                    val bob = test.member("Bob").id
                    val removed = right.leave(bob)
                    right.transition(Phase.Ending(null))
                    val joined = right.join(test.member("Carol")).failureOrNull()
                    answers.set(listOf(removed, joined is SculkFailure.OperationFailed, right.state, right.participant(bob)?.name))
                    asked.meet()
                }
            }
        }
        val rightSpec = plainGame {
            onLeave { participant, _ -> order += "${participant.name} left in ${game.state}" }
            state(Phase.Playing) {
                onEnter {
                    inside.meet()
                    left.end()
                    asked.meet()
                    order += "handler done"
                }
            }
            state<Phase.Ending> { onEnter { order += "ending" } }
        }
        test = GameTester(plainGame())
        test.use {
            left = test.games.start(leftSpec)
            right = test.games.start(rightSpec)
            left.join(test.member("Alice"))
            listOf("Bob", "Dave").forEach { right.join(test.member(it)) }
            together({ left.transition(Phase.Playing) }, { right.transition(Phase.Playing) })
            assertEquals(listOf(true, true, Phase.Playing, "Bob"), answers.get())
            assertEquals(listOf("handler done", "Bob left in Playing", "ending"), order.toList())
            assertTrue(left.isEnded)
            assertNull(test.games.gameOf(test.member("Carol").id))
        }
    }

    @Test
    fun `a handler changes another game that is free at once`() {
        val seen = mutableListOf<Any?>()
        lateinit var other: Game<Phase>
        val spec = plainGame {
            onLeave { participant, _ ->
                seen += other.join(participant.member).refusal()
                other.transition(Phase.Playing)
                seen += other.state
            }
        }
        GameTester(spec).use { test ->
            other = test.games.start(plainGame())
            test.join("Alice")
            test.leave("Alice")
            assertEquals(listOf(null, Phase.Playing), seen)
            assertSame(other, test.games.gameOf(test.member("Alice").id))
        }
    }

    @Test
    fun `a member joining while the game's scope closes is refused and free to join another game`() {
        val admitting = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val spec = plainGame {
            admit {
                admitting.countDown()
                proceed.reached()
                null
            }
        }
        GameTester(spec).use { test ->
            val game = test.game
            val alice = test.member("Alice")
            val answer = AtomicReference<SculkResult<GameParticipant>>()
            together(
                { answer.set(game.join(alice)) },
                {
                    admitting.reached()
                    game.scope.close()
                },
                {
                    admitting.reached()
                    // Once closed it refuses new children, while its end waits for the join to leave the lock.
                    while (!game.scope.isClosed) Thread.onSpinWait()
                    proceed.countDown()
                },
            )
            assertEquals(GameRefused.Reason.ENDED, answer.get().refusal())
            assertTrue(game.isEnded)
            assertNull(test.games.gameOf(alice.id))
            assertInstanceOf(SculkResult.Success::class.java, test.games.start(plainGame()).join(alice))
        }
    }

    @Test
    fun `a listener waiting for a state to be left never runs in the next one`() {
        val leaving = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val heard = AtomicInteger()
        val spec = plainGame {
            state(Phase.Playing) {
                onEnter { events.listen<Hit> { heard.incrementAndGet() } }
                onExit {
                    leaving.countDown()
                    delivered.reached()
                }
            }
        }
        GameTester(spec).use { test ->
            test.join("Alice")
            test.game.transition(Phase.Playing)
            // Straight from the platform, so it runs while the game is locked: the event is then already on its way.
            test.host.events(test.game, test.scope).listen<Hit>(EventPriority.LOWEST) { delivered.countDown() }
            together(
                { test.game.transition(Phase.Ending(null)) },
                {
                    leaving.reached()
                    test.fire(Hit())
                },
            )
            assertEquals(0, heard.get())
        }
    }

    @Test
    fun `a listener decides an event another game's handler fires while its own game is busy`() {
        val busy = CountDownLatch(1)
        val fired = CountDownLatch(1)
        val hit = Hit()
        lateinit var target: Game<Phase>
        lateinit var test: GameTester<Phase>
        val attacking = plainGame { state(Phase.Playing) { onEnter { test.executor.run { test.host.fire(target, hit) } } } }
        val defending = plainGame {
            state(Phase.Lobby) {
                onEnter { events.listen<Hit> { it.absorbed = true } }
                onJoin {
                    busy.countDown()
                    fired.reached()
                }
            }
        }
        test = GameTester(plainGame())
        test.use {
            target = test.games.start(defending)
            val attacker = test.games.start(attacking)
            attacker.join(test.member("Alice"))
            together(
                { target.join(test.member("Bob")) },
                {
                    busy.reached()
                    attacker.transition(Phase.Playing)
                    fired.countDown()
                },
            )
            assertTrue(hit.absorbed)
        }
    }

    private companion object {
        const val WAIT_SECONDS = 5L
        const val JOIN_MILLIS = 15_000L
    }
}
