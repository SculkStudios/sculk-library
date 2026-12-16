package studio.sculk.leaderboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.data.Database
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.getOrThrow
import studio.sculk.leaderboard.SqlLeaderboardStore.Engine
import java.nio.file.Path
import java.sql.Connection

class MemoryLeaderboardStoreTest : LeaderboardStoreContract() {
    override suspend fun store(): LeaderboardStore = LeaderboardStore.memory()
}

class SqlLeaderboardStoreTest : LeaderboardStoreContract() {
    @TempDir
    lateinit var directory: Path

    private var database: Database? = null

    private suspend fun database(): Database =
        database ?: Database.open(scope, Sqlite.file(directory.resolve("boards.db"))).getOrThrow().also { database = it }

    override suspend fun store(): LeaderboardStore = LeaderboardStore.sql(database()).getOrThrow()

    private fun Connection.strings(sql: String, column: String): List<String> = createStatement().use { statement ->
        statement.executeQuery(sql).use { rows -> generateSequence { if (rows.next()) rows.getString(column) else null }.toList() }
    }

    @Test
    fun `opening the store twice finds the table and the rank index on score, tie and member`() = real {
        store()
        store()
        val columns = database().connection { it.strings("PRAGMA index_info('sculk_leaderboards_rank')", "name") }.getOrThrow()
        assertEquals(listOf("board", "period", "score", "tie", "member"), columns)
        val versions = database().connection { it.strings("SELECT version FROM sculk_leaderboards_history ORDER BY version", "version") }
        assertEquals(listOf("1", "2"), versions.getOrThrow())
    }

    @Test
    fun `a table made before ties is migrated in place, keeps its scores and ranks them by key`() = real {
        database().connection { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    "CREATE TABLE sculk_leaderboards (board VARCHAR(48) NOT NULL, period VARCHAR(16) NOT NULL, " +
                        "member VARCHAR(128) NOT NULL, score DOUBLE PRECISION NOT NULL, PRIMARY KEY (board, period, member))",
                )
                statement.execute("CREATE INDEX sculk_leaderboards_rank ON sculk_leaderboards (board, period, score, member)")
                statement.execute("INSERT INTO sculk_leaderboards VALUES ('kills', 'all', 'alice', 3.0), ('kills', 'all', 'bob', 3.0)")
            }
        }.getOrThrow()
        val store = store()
        assertEquals(3.0, store.score("kills", "all", "alice").getOrThrow())
        assertEquals(
            listOf(StoredScore("bob", 3.0), StoredScore("alice", 3.0)),
            store.range("kills", "all", ScoreOrder.HIGHEST_FIRST, TieOrder.KEY, 0, 10).getOrThrow(),
        )
        val columns = database().connection { it.strings("PRAGMA index_info('sculk_leaderboards_rank')", "name") }.getOrThrow()
        assertEquals(listOf("board", "period", "score", "tie", "member"), columns)
    }

    @Test
    fun `a table name that is not a plain identifier, or too long to suffix, is a programming error`() = real {
        val opened = Database.open(scope, Sqlite.file(directory.resolve("other.db"))).getOrThrow()
        assertThrows<IllegalArgumentException> { LeaderboardStore.sql(opened, "boards; DROP TABLE x") }
        assertThrows<IllegalArgumentException> { LeaderboardStore.sql(opened, "b".repeat(49)) }
    }
}

class SqlLeaderboardStatementsTest {
    @Test
    fun `MySQL and MariaDB count the ranks above as an OR a range scan can use`() {
        val sql = SqlLeaderboardStore.Statements("boards", Engine.MYSQL)
        assertEquals(
            "SELECT COUNT(*) FROM boards WHERE board = ? AND period = ? " +
                "AND (score > ? OR (score = ? AND (tie > ? OR (tie = ? AND member > ?)))) AND member <> ?",
            sql.aboveDescending,
        )
        assertEquals(
            "SELECT member, score, tie FROM boards WHERE board = ? AND period = ? ORDER BY score ASC, tie ASC, member ASC LIMIT ? OFFSET ?",
            sql.ascending,
        )
    }

    @Test
    fun `MySQL and MariaDB assign the tie before the score, since they apply assignments in order`() {
        assertEquals(
            "INSERT INTO boards (board, period, member, score, tie) VALUES (?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE " +
                "tie = CASE WHEN VALUES(score) = score THEN tie ELSE VALUES(tie) END, score = VALUES(score)",
            SqlLeaderboardStore.Statements("boards", Engine.MYSQL).set,
        )
    }

    @Test
    fun `PostgreSQL and SQLite count the ranks above with a row comparison the index serves`() {
        val sql = SqlLeaderboardStore.Statements("boards", Engine.POSTGRES)
        assertEquals(
            "SELECT COUNT(*) FROM boards WHERE board = ? AND period = ? AND (score, tie, member) < (?, ?, ?) AND member <> ?",
            sql.aboveAscending,
        )
        assertEquals(
            "INSERT INTO boards (board, period, member, score, tie) VALUES (?, ?, ?, ?, ?) " +
                "ON CONFLICT (board, period, member) DO UPDATE SET " +
                "tie = CASE WHEN boards.score + excluded.score = boards.score THEN boards.tie ELSE excluded.tie END, " +
                "score = boards.score + excluded.score",
            sql.add,
        )
    }

    @Test
    fun `every engine creates the table first and then adds the tie to the rank index`() {
        val mysql = SqlLeaderboardStore.migrations("boards", Engine.MYSQL)
        assertEquals(listOf(1, 2), mysql.map { it.version })
        assertEquals(
            listOf(
                "ALTER TABLE boards ADD COLUMN tie BIGINT NOT NULL DEFAULT 0, DROP INDEX boards_rank, " +
                    "ADD INDEX boards_rank (board, period, score, tie, member)",
            ),
            mysql[1].statements,
        )
        val postgres = SqlLeaderboardStore.migrations("boards", Engine.POSTGRES)
        assertEquals(true, postgres[0].statements[0].contains("member VARCHAR(128) COLLATE \"C\" NOT NULL"))
        assertEquals("CREATE INDEX boards_rank ON boards (board, period, score, tie, member)", postgres[1].statements.last())
    }
}
