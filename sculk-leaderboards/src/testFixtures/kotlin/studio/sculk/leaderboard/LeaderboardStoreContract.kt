package studio.sculk.leaderboard

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.execution.SculkScope
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.days

/**
 * The contract of [LeaderboardStore], run through a [Leaderboard] against every backend. A backend's test
 * extends this and opens a store in [store]; every test here must pass unchanged.
 */
public abstract class LeaderboardStoreContract {
    /** Owns every board and store a test opens; closed after each test. */
    protected val scope: SculkScope = SculkScope.root("test", FakeExecutor()) { throw it }

    /** Decides the boards' periods. */
    protected val clock: FakeClock = FakeClock(Instant.parse("2026-12-14T12:00:00Z"))

    /** A store of the backend under test, empty of the boards these tests use. */
    protected abstract suspend fun store(): LeaderboardStore

    @AfterEach
    public fun close() {
        scope.close()
    }

    // Real time: the SQL store's pool waits are wall-clock.
    protected fun real(block: suspend CoroutineScope.() -> Unit): TestResult = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun board(
        name: String = "kills",
        order: ScoreOrder = ScoreOrder.HIGHEST_FIRST,
        period: LeaderboardPeriod = LeaderboardPeriod.AllTime,
        store: LeaderboardStore? = null,
    ): Leaderboard<String> = Leaderboard.open(
        scope,
        LeaderboardSettings(name, order, period, refreshEvery = null),
        store ?: store(),
        LeaderboardKey.STRING,
        clock = clock,
    )

    @Test
    public fun `the highest score ranks first, and ties rank by key as Valkey orders them`(): TestResult = real {
        val board = board()
        board.record("alice", 10.0).getOrThrow()
        board.record("bob", 30.0).getOrThrow()
        board.record("carol", 20.0).getOrThrow()
        board.record("dave", 20.0).getOrThrow()
        assertEquals(
            listOf(LeaderboardEntry(1, "bob", 30.0), LeaderboardEntry(2, "dave", 20.0), LeaderboardEntry(3, "carol", 20.0)),
            board.top(3).getOrThrow(),
        )
        assertEquals(3L, board.rank("carol").getOrThrow())
        assertEquals(LeaderboardEntry(4, "alice", 10.0), board.entry("alice").getOrThrow())
        assertNull(board.rank("nobody").getOrThrow())
        assertEquals(4L, board.size().getOrThrow())
    }

    @Test
    public fun `the lowest score ranks first on an ascending board, ties smaller key first`(): TestResult = real {
        val board = board(name = "race", order = ScoreOrder.LOWEST_FIRST)
        board.record("alice", 61.5).getOrThrow()
        board.record("bob", 59.25).getOrThrow()
        board.record("carol", 59.25).getOrThrow()
        assertEquals(listOf("bob", "carol", "alice"), board.top(10).getOrThrow().map { it.key })
        assertEquals(1L, board.rank("bob").getOrThrow())
    }

    @Test
    public fun `add counts up from zero and record replaces`(): TestResult = real {
        val board = board()
        assertEquals(1.0, board.add("alice", 1.0).getOrThrow())
        assertEquals(3.5, board.add("alice", 2.5).getOrThrow())
        board.record("alice", 2.0).getOrThrow()
        assertEquals(2.0, board.score("alice").getOrThrow())
        assertNull(board.score("bob").getOrThrow())
    }

    @Test
    public fun `recordBest keeps only a better score, by the board's order`(): TestResult = real {
        val high = board()
        assertEquals(50.0, high.recordBest("alice", 50.0).getOrThrow())
        assertEquals(50.0, high.recordBest("alice", 40.0).getOrThrow())
        assertEquals(70.0, high.recordBest("alice", 70.0).getOrThrow())
        val low = board(name = "race", order = ScoreOrder.LOWEST_FIRST)
        assertEquals(60.0, low.recordBest("alice", 60.0).getOrThrow())
        assertEquals(55.0, low.recordBest("alice", 55.0).getOrThrow())
        assertEquals(55.0, low.recordBest("alice", 58.0).getOrThrow())
    }

    @Test
    public fun `pages and the entries around a key are counted from the right rank`(): TestResult = real {
        val board = board()
        (1..20).forEach { board.record("p%02d".format(it), it.toDouble()).getOrThrow() }
        assertEquals(listOf(11L, 12L, 13L), board.page(11, 3).getOrThrow().map { it.rank })
        assertEquals(listOf("p10", "p09", "p08"), board.page(11, 3).getOrThrow().map { it.key })
        assertEquals(listOf("p12", "p11", "p10", "p09", "p08"), board.around("p10", 2).getOrThrow().map { it.key })
        assertEquals(listOf("p20", "p19", "p18"), board.around("p20", 2).getOrThrow().map { it.key })
        assertEquals(listOf("p02", "p01"), board.around("p01", 1).getOrThrow().map { it.key })
        assertEquals(emptyList<LeaderboardEntry<String>>(), board.around("nobody", 2).getOrThrow())
        assertEquals(emptyList<LeaderboardEntry<String>>(), board.page(30, 5).getOrThrow())
    }

    @Test
    public fun `remove and reset empty a key or the period, and boards in one store stay apart`(): TestResult = real {
        val store = store()
        val kills = board(store = store)
        val deaths = board(name = "deaths", store = store)
        kills.record("alice", 1.0).getOrThrow()
        kills.record("bob", 2.0).getOrThrow()
        deaths.record("alice", 9.0).getOrThrow()
        assertEquals(true, kills.remove("alice").getOrThrow())
        assertEquals(false, kills.remove("alice").getOrThrow())
        assertEquals(listOf("bob"), kills.top(5).getOrThrow().map { it.key })
        kills.reset().getOrThrow()
        assertEquals(0L, kills.size().getOrThrow())
        assertEquals(9.0, deaths.score("alice").getOrThrow())
    }

    @Test
    public fun `a daily board starts empty each day and clears periods older than the ones it keeps`(): TestResult = real {
        val store = store()
        val board = board(period = LeaderboardPeriod.Daily(ZoneOffset.UTC), store = store)
        board.record("alice", 5.0).getOrThrow()
        clock.advance(1.days)
        assertEquals(0L, board.size().getOrThrow())
        assertEquals(1L, store.size("kills", "d2026-12-14").getOrThrow(), "yesterday is kept")
        board.record("bob", 1.0).getOrThrow()
        clock.advance(1.days)
        board.size().getOrThrow()
        assertEquals(0L, store.size("kills", "d2026-12-14").getOrThrow(), "the day before yesterday is cleared")
        assertEquals(1L, store.size("kills", "d2026-12-15").getOrThrow())
    }

    @Test
    public fun `a score that is not finite is a programming error`(): TestResult = real {
        val board = board()
        assertThrows<IllegalArgumentException> { board.record("alice", Double.NaN) }
        assertThrows<IllegalArgumentException> { board.add("alice", Double.POSITIVE_INFINITY) }
    }

    @Test
    public fun `a closed board answers closed`(): TestResult = real {
        val board = board()
        board.close()
        assertInstanceOf(SculkFailure.Closed::class.java, board.record("alice", 1.0).failureOrNull())
    }
}
