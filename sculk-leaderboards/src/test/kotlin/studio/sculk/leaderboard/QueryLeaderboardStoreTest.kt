package studio.sculk.leaderboard

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.data.Database
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.execution.SculkScope
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow
import studio.sculk.leaderboard.SqlLeaderboardStore.Engine
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import java.time.Instant
import kotlin.time.Duration.Companion.days

class QueryLeaderboardStoreTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val clock = FakeClock(Instant.parse("2026-12-14T12:00:00Z"))

    @AfterEach
    fun close() {
        scope.close()
    }

    private fun real(block: suspend CoroutineScope.() -> Unit): TestResult = runTest { withContext(Dispatchers.Default) { block() } }

    /** A plugin's own table, with a camel-case column as a sculk-data repository would name it. */
    private suspend fun votes(): Database {
        val database = Database.open(scope, Sqlite.file(directory.resolve("votes.db"))).getOrThrow()
        database.connection { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE vote_players (uuid VARCHAR(36) PRIMARY KEY, votes INTEGER, \"lastVote\" BIGINT)")
                statement.execute("CREATE INDEX vote_players_rank ON vote_players (votes, \"lastVote\", uuid)")
                statement.execute(
                    "INSERT INTO vote_players VALUES ('a', 5, 100), ('b', 5, 200), ('c', 9, 50), ('d', 5, 200), " +
                        "('e', NULL, 1), ('f', 3, NULL)",
                )
            }
        }.getOrThrow()
        return database
    }

    private fun board(store: LeaderboardStore, ties: TieOrder, order: ScoreOrder = ScoreOrder.HIGHEST_FIRST): Leaderboard<String> =
        Leaderboard.open(
            scope,
            LeaderboardSettings("votes", order, refreshEvery = null, ties = ties),
            store,
            LeaderboardKey.STRING,
            clock = clock,
        )

    @Test
    fun `a board ranks straight from the plugin's table by score, then by its time column, then by key`() = real {
        val store = LeaderboardStore.query(votes(), "vote_players", member = "uuid", score = "votes", time = "lastVote").getOrThrow()
        val latest = board(store, TieOrder.LATEST_FIRST)
        assertEquals(listOf("c", "d", "b", "a"), latest.top(10).getOrThrow().map { it.key })
        assertEquals(listOf(50L, 200L, 200L, 100L), latest.top(10).getOrThrow().map { it.reachedAt?.toEpochMilli() })
        assertEquals(LeaderboardEntry(3, "b", 5.0), latest.entry("b").getOrThrow())
        assertEquals(listOf("d", "b", "a"), latest.around("b", 1).getOrThrow().map { it.key })
        assertEquals(listOf(3L, 4L), latest.page(3, 5).getOrThrow().map { it.rank })
        assertEquals(4L, latest.size().getOrThrow())
        assertEquals(listOf("c", "a", "d", "b"), board(store, TieOrder.EARLIEST_FIRST).top(10).getOrThrow().map { it.key })
        assertEquals(listOf("c", "d", "b", "a"), board(store, TieOrder.KEY).top(10).getOrThrow().map { it.key })
        assertEquals(listOf(null), board(store, TieOrder.KEY).top(10).getOrThrow().map { it.reachedAt }.distinct())
        val lowest = board(store, TieOrder.LATEST_FIRST, ScoreOrder.LOWEST_FIRST)
        assertEquals(listOf("b", "d", "a", "c"), lowest.top(10).getOrThrow().map { it.key })
        assertEquals(3L, lowest.rank("a").getOrThrow())
    }

    @Test
    fun `a row without a score, or without a time when there is a time column, has no entry`() = real {
        val database = votes()
        val timed = board(LeaderboardStore.query(database, "vote_players", "uuid", "votes", time = "lastVote").getOrThrow(), TieOrder.KEY)
        assertNull(timed.entry("e").getOrThrow())
        assertNull(timed.score("f").getOrThrow())
        assertNull(timed.rank("f").getOrThrow())
        val untimed = board(LeaderboardStore.query(database, "vote_players", "uuid", "votes").getOrThrow(), TieOrder.KEY)
        assertEquals(5L, untimed.size().getOrThrow())
        assertEquals(LeaderboardEntry(5, "f", 3.0), untimed.entry("f").getOrThrow())
    }

    @Test
    fun `the store never writes the plugin's table`() = real {
        val store = LeaderboardStore.query(votes(), "vote_players", "uuid", "votes").getOrThrow()
        val board = board(store, TieOrder.KEY)
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, board.add("a", 1.0).failureOrNull())
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, board.record("a", 1.0).failureOrNull())
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, board.recordBest("a", 99.0).failureOrNull())
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, board.remove("a").failureOrNull())
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, board.reset().failureOrNull())
        assertEquals(5.0, board.score("a").getOrThrow())
    }

    @Test
    fun `a period column gives each period its own rows, and old periods are left to the plugin`() = real {
        val database = Database.open(scope, Sqlite.file(directory.resolve("periods.db"))).getOrThrow()
        database.connection { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE daily_votes (uuid VARCHAR(36), day VARCHAR(16), votes INTEGER, PRIMARY KEY (day, uuid))")
                statement.execute(
                    "INSERT INTO daily_votes VALUES ('a', 'd2026-12-13', 7), ('a', 'd2026-12-14', 1), ('b', 'd2026-12-14', 2)",
                )
            }
        }.getOrThrow()
        val store = LeaderboardStore.query(database, "daily_votes", "uuid", "votes", period = "day").getOrThrow()
        val board = Leaderboard.open(
            scope,
            LeaderboardSettings("daily-votes", period = LeaderboardPeriod.Daily(), refreshEvery = null),
            store,
            LeaderboardKey.STRING,
            clock = clock,
        )
        assertEquals(listOf("b", "a"), board.top(10).getOrThrow().map { it.key })
        assertEquals(1.0, board.score("a").getOrThrow())
        clock.advance(1.days)
        assertEquals(0L, board.size().getOrThrow())
        assertEquals(7.0, store.score("daily-votes", "d2026-12-13", "a").getOrThrow())
    }

    @Test
    fun `without a period column only an all-time board reads, and another fails clearly`() = real {
        val store = LeaderboardStore.query(votes(), "vote_players", "uuid", "votes").getOrThrow()
        val daily = Leaderboard.open(
            scope,
            LeaderboardSettings("daily-votes", period = LeaderboardPeriod.Daily(), refreshEvery = null),
            store,
            LeaderboardKey.STRING,
            clock = clock,
        )
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, daily.top(10).failureOrNull())
    }

    @Test
    fun `a time tie order without a time column refuses the board, and a missing column fails the store`() = real {
        val database = votes()
        val store = LeaderboardStore.query(database, "vote_players", "uuid", "votes").getOrThrow()
        assertEquals(false, store.supports(TieOrder.LATEST_FIRST))
        assertThrows<IllegalArgumentException> { board(store, TieOrder.LATEST_FIRST) }
        assertNotNull(LeaderboardStore.query(database, "vote_players", "uuid", "points").failureOrNull())
        assertNotNull(LeaderboardStore.query(database, "players", "uuid", "votes").failureOrNull())
    }

    /** A plugin's table where a season reset left zeros, with each player's name beside the score. */
    private suspend fun seasons(): Database {
        val database = Database.open(scope, Sqlite.file(directory.resolve("seasons.db"))).getOrThrow()
        database.connection { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE season_players (uuid VARCHAR(36) PRIMARY KEY, name TEXT, \"seasonVotes\" INTEGER)")
                statement.execute(
                    "INSERT INTO season_players VALUES ('a', 'Alex', 4), ('b', 'Bo', 0), ('c', 'Cat', 7), ('d', NULL, 2), ('e', 'Eve', 0)",
                )
            }
        }.getOrThrow()
        return database
    }

    @Test
    fun `scoreAbove leaves rows at or below it off the board, and size, rank and pages count the same rows`() = real {
        val database = seasons()
        val store = LeaderboardStore.query(database, "season_players", "uuid", "seasonVotes", scoreAbove = 0.0).getOrThrow()
        val board = board(store, TieOrder.KEY)

        assertEquals(listOf("c", "a", "d"), board.top(10).getOrThrow().map { it.key })
        assertEquals(3L, board.size().getOrThrow())
        assertEquals(3L, board.rank("d").getOrThrow())
        assertNull(board.rank("b").getOrThrow())
        assertNull(board.score("e").getOrThrow())
        assertNull(board.entry("b").getOrThrow())
        assertEquals(listOf("d"), board.page(3, 10).getOrThrow().map { it.key })
        assertEquals(listOf("a", "d"), board.around("d", 1).getOrThrow().map { it.key })
        val everyone = board(LeaderboardStore.query(database, "season_players", "uuid", "seasonVotes").getOrThrow(), TieOrder.KEY)
        assertEquals(5L, everyone.size().getOrThrow())
    }

    @Test
    fun `a name column puts each member's display name on its entries and in the snapshot without a lookup`() = real {
        val store = LeaderboardStore.query(seasons(), "season_players", "uuid", "seasonVotes", name = "name", scoreAbove = 0.0)
            .getOrThrow()
        val lookups = mutableListOf<String>()
        val board = Leaderboard.open(
            scope,
            LeaderboardSettings("season", refreshEvery = null),
            store,
            LeaderboardKey.STRING,
            names = { key -> "looked up $key".also { lookups += key } },
            clock = clock,
        )

        assertEquals(
            listOf(LeaderboardEntry(1, "c", 7.0, "Cat"), LeaderboardEntry(2, "a", 4.0, "Alex"), LeaderboardEntry(3, "d", 2.0, null)),
            board.top(10).getOrThrow(),
        )
        assertEquals(mapOf("c" to "Cat", "a" to "Alex", "d" to "looked up d"), board.refresh().getOrThrow().names)
        assertEquals(listOf("d"), lookups)
    }

    @Test
    fun `a name that is not a plain identifier is a programming error`() = real {
        val database = votes()
        assertThrows<IllegalArgumentException> { LeaderboardStore.query(database, "vote_players; DROP TABLE x", "uuid", "votes") }
        assertThrows<IllegalArgumentException> { LeaderboardStore.query(database, "vote_players", "uuid", "votes", time = "last vote") }
    }
}

class QuerySqlTest {
    private val timed = QueryColumns("vote_players", "uuid", "votes", "lastVote", null)

    private fun QuerySql.at(order: ScoreOrder, ties: TieOrder): QuerySql.Ordering = checkNotNull(ordering(order, ties))

    @Test
    fun `MySQL and MariaDB quote with backticks and rank earliest first against the score's direction`() {
        val sql = QuerySql(Engine.MYSQL, timed).at(ScoreOrder.HIGHEST_FIRST, TieOrder.EARLIEST_FIRST)
        assertEquals(
            "SELECT `uuid`, `votes`, `lastVote` FROM `vote_players` WHERE `votes` IS NOT NULL AND `lastVote` IS NOT NULL " +
                "ORDER BY `votes` DESC, `lastVote` ASC, `uuid` DESC LIMIT ? OFFSET ?",
            sql.range,
        )
        assertEquals(
            "SELECT COUNT(*) FROM `vote_players` WHERE `votes` IS NOT NULL AND `lastVote` IS NOT NULL " +
                "AND (`votes` > ? OR (`votes` = ? AND (`lastVote` < ? OR (`lastVote` = ? AND `uuid` > ?)))) AND `uuid` <> ?",
            sql.position,
        )
    }

    @Test
    fun `PostgreSQL quotes names, filters by the period column and casts a member it cannot compare as text`() {
        val sql = QuerySql(Engine.POSTGRES, QueryColumns("vote_periods", "uuid", "votes", null, "period"), "CAST(? AS uuid)")
        assertEquals(
            "SELECT \"votes\" FROM \"vote_periods\" WHERE \"period\" = ? AND \"votes\" IS NOT NULL AND \"uuid\" = CAST(? AS uuid)",
            sql.row,
        )
        assertEquals(
            "SELECT COUNT(*) FROM \"vote_periods\" WHERE \"period\" = ? AND \"votes\" IS NOT NULL " +
                "AND (\"votes\" < ? OR (\"votes\" = ? AND \"uuid\" < CAST(? AS uuid))) AND \"uuid\" <> CAST(? AS uuid)",
            sql.at(ScoreOrder.LOWEST_FIRST, TieOrder.KEY).position,
        )
        assertNull(sql.ordering(ScoreOrder.HIGHEST_FIRST, TieOrder.LATEST_FIRST))
    }

    @Test
    fun `a score threshold binds after the period in place of the null check, and a name column is read with each page`() {
        val columns = QueryColumns("vote_players", "uuid", "seasonVotes", null, "period", name = "name", scoreAbove = 0.0)
        val mysql = QuerySql(Engine.MYSQL, columns)
        val postgres = QuerySql(Engine.POSTGRES, columns)

        assertEquals(
            "SELECT `uuid`, `seasonVotes`, `name` FROM `vote_players` WHERE `period` = ? AND `seasonVotes` > ? " +
                "ORDER BY `seasonVotes` DESC, `uuid` DESC LIMIT ? OFFSET ?",
            mysql.at(ScoreOrder.HIGHEST_FIRST, TieOrder.KEY).range,
        )
        assertEquals("SELECT COUNT(*) FROM `vote_players` WHERE `period` = ? AND `seasonVotes` > ?", mysql.size)
        assertEquals(
            "SELECT COUNT(*) FROM \"vote_players\" WHERE \"period\" = ? AND \"seasonVotes\" > ? " +
                "AND (\"seasonVotes\" > ? OR (\"seasonVotes\" = ? AND \"uuid\" > ?)) AND \"uuid\" <> ?",
            postgres.at(ScoreOrder.HIGHEST_FIRST, TieOrder.KEY).position,
        )
        assertEquals(
            "SELECT `uuid`, `seasonVotes`, `period`, `name` FROM `vote_players` WHERE 1 = 0",
            QuerySql.probe(Engine.MYSQL, columns),
        )
        assertThrows<IllegalArgumentException> { QueryColumns("t", "m", "s", null, null, scoreAbove = Double.NaN) }
    }

    @Test
    fun `opening reads no rows but names every column, so a missing one fails at once`() {
        assertEquals(
            "SELECT `uuid`, `votes`, `lastVote` FROM `vote_players` WHERE 1 = 0",
            QuerySql.probe(Engine.MYSQL, timed),
        )
    }
}
