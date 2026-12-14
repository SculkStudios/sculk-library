package studio.sculk.game.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.game.CountdownFrame
import studio.sculk.game.Game
import studio.sculk.game.GameMember
import studio.sculk.game.GameParticipant
import studio.sculk.game.GamePool
import studio.sculk.game.GameSpec
import studio.sculk.game.GameVenue
import studio.sculk.game.GameVenues
import studio.sculk.game.Games
import studio.sculk.game.LeaveReason
import studio.sculk.game.PoolSettings
import studio.sculk.game.QueueTicket
import studio.sculk.testkit.FakeExecutor
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Plays a game of [spec] without a server, on game time the test moves: the real state machine,
 * countdowns, joins, teams, rejoins and pools, driven by a [FakeExecutor] and recorded by a
 * [RecordingGameHost]. Needs `sculk-testkit` on the test classpath.
 *
 * ```kotlin
 * GameTester(lastOneStanding).use { test ->
 *     test.join("Alice")
 *     test.join("Bob")
 *     test.advanceSeconds(10)
 *     assertEquals(Phase.Playing, test.state)
 *     test.game.eliminate(test.participant("Bob").id)
 *     assertEquals(Phase.Ending(test.participant("Alice")), test.state)
 * }
 * ```
 *
 * Members are named: [member] makes the same member, with a UUID derived from the name, for the same
 * name every time. A handler that throws fails the next call of the tester with that exception,
 * where a server would only log it. Not thread-safe: a test drives it from one thread.
 */
@SculkExperimental
public class GameTester<S : Any>(
    public val spec: GameSpec<S>,
    /** The venue [game] is played at, or null for none. */
    private val venue: GameVenue? = null,
    /** Runs the game's timers and tasks; Paper's single thread unless given another model. */
    public val executor: FakeExecutor = FakeExecutor(FakeExecutor.ThreadModel.SINGLE_THREAD),
) : AutoCloseable {
    private val failed = CopyOnWriteArrayList<Throwable>()
    private val members = ConcurrentHashMap<String, GameMember>()

    /** Records what the game asked of the platform. */
    public val host: RecordingGameHost = RecordingGameHost()

    /** The root scope every game and pool of this tester belongs to. */
    public val scope: SculkScope = SculkScope.root("game-test", executor) { failed += it }

    /** The games service the tester starts games and pools with. */
    public val games: Games = Games(scope, host)

    @Volatile private var pooled = false

    /** The game under test, started on first use, or by the first [advance] of a tester that opened no [pool]. */
    public val game: Game<S> get() = started()

    private val startedGame = lazy { games.start(spec, venue) }

    /** Failures handlers reported, oldest first; the tester throws the first at its next call. */
    public val failures: List<Throwable> get() = failed.toList()

    /** [game]'s current state. */
    public val state: S get() = checked { game.state }

    /** [game]'s running timer or countdown as it stands, or null. */
    public val countdown: CountdownFrame? get() = checked { game.countdown }

    /** Every countdown frame [game] showed participants, in order; null where it hid the countdown. */
    public val frames: List<CountdownFrame?> get() = checked { host.frames(game) }

    /** The member named [name], made on first use; holding every permission unless [permissions] is given then. */
    public fun member(name: String, permissions: Set<String>? = null): GameMember = members.computeIfAbsent(name) {
        GameMember.of(UUID.nameUUIDFromBytes("game-member:$name".toByteArray()), name, permissions)
    }

    /** Joins the member named [name] to [game] as a player; throws [AssertionError] when the game refuses. */
    public fun join(name: String): GameParticipant = expect("join", game.join(member(name)))

    /** Joins the member named [name] to [game] as a spectator; throws [AssertionError] when the game refuses. */
    public fun spectate(name: String): GameParticipant = expect("spectate", game.spectate(member(name)))

    /** Tries to join the member named [name] as a player and returns what the game answered. */
    public fun tryJoin(name: String): SculkResult<GameParticipant> = checked { game.join(member(name)) }

    /** The participant named [name] in [game]; throws [AssertionError] when there is none. */
    public fun participant(name: String): GameParticipant = checked {
        game.participant(member(name).id) ?: throw AssertionError("$name is not in ${game.name}; it has ${game.participants}.")
    }

    /** Removes the member named [name] from [game] for [reason]; false when they were not in it. */
    public fun leave(name: String, reason: LeaveReason = LeaveReason.LEFT): Boolean = checked { game.leave(member(name).id, reason) }

    /** The member named [name] leaves the server, as a platform reports a quit. */
    public fun disconnect(name: String) {
        checked { games.disconnected(member(name).id) }
    }

    /** The member named [name] comes back to the server; returns the game that kept their place, or null. */
    public fun reconnect(name: String): Game<*>? = checked { games.reconnected(member(name)) }

    /** Eliminates the player named [name] from [game]; false when they are not one of its players. */
    public fun eliminate(name: String): Boolean = checked { game.eliminate(member(name).id) }

    /** Fires [event] at [game]'s handlers, as the platform would deliver an event about its participants; returns it. */
    public fun <E : Any> fire(event: E): E = checked { executor.run { host.fire(game, event) } }

    /**
     * Advances game time by [ticks], running every timer, countdown and task due. Starts [game] first
     * unless the tester opened a [pool], whose games are the ones under test.
     */
    public fun advance(ticks: Int = 1) {
        require(ticks >= 0) { "Time moves forward, not by $ticks ticks." }
        checked {
            if (!pooled) started()
            executor.tick(ticks)
        }
    }

    /** Advances game time by [seconds] of twenty ticks each. */
    public fun advanceSeconds(seconds: Int) {
        advance(seconds * TICKS_PER_SECOND)
    }

    /** Advances one tick at a time until [condition] holds; throws [AssertionError] after [maxTicks]. */
    public fun advanceUntil(maxTicks: Int = 10_000, condition: () -> Boolean) {
        var ticks = 0
        while (!checked(condition)) {
            if (++ticks > maxTicks) {
                throw AssertionError("The condition did not hold within $maxTicks ticks; ${game.name} is in ${game.state}.")
            }
            advance()
        }
    }

    /** Opens a pool of [spec] at [venues], owned by this tester; see [GamePool]. */
    public fun pool(venues: GameVenues = FakeVenues(), settings: PoolSettings = PoolSettings()): GamePool<S> = checked {
        pooled = true
        games.pool(spec, venues, settings)
    }

    /** Queues the member named [name] in [pool]; throws [AssertionError] when the pool refuses. */
    public fun enqueue(pool: GamePool<S>, name: String): QueueTicket<S> = expect("queue for", pool.enqueue(member(name)))

    /** Ends every game and pool of the tester, then throws the first failure a handler reported, if any. */
    override fun close() {
        try {
            scope.close()
        } finally {
            executor.shutdown()
        }
        rethrow()
    }

    private fun <T> expect(action: String, result: SculkResult<T>): T = checked {
        when (result) {
            is SculkResult.Success -> result.value
            is SculkFailure -> throw AssertionError("Expected to $action ${spec.id}, but: ${result.describe()}")
        }
    }

    private inline fun <T> checked(block: () -> T): T {
        rethrow()
        val result = block()
        rethrow()
        return result
    }

    private fun started(): Game<S> = startedGame.value

    private fun rethrow() {
        val first = failed.firstOrNull() ?: return
        failed.clear()
        throw first
    }

    private companion object {
        const val TICKS_PER_SECOND = 20
    }
}
