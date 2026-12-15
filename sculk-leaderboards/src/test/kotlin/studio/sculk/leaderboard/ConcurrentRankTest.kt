package studio.sculk.leaderboard

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/** Ranks read while another server writes the same SQLite file, its write landing between any two statements of one read. */
class ConcurrentRankTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val file get() = directory.resolve("boards.db")

    @AfterEach
    fun close() {
        scope.close()
    }

    private fun real(block: suspend CoroutineScope.() -> Unit): TestResult = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun database(): Database = Database.open(scope, Sqlite.file(file)).getOrThrow()

    private fun elsewhere(sql: String) = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}").use { connection ->
        connection.createStatement().use { it.executeUpdate(sql) }
    }

    private fun board(store: LeaderboardStore): Leaderboard<String> =
        Leaderboard.open(scope, LeaderboardSettings("kills", refreshEvery = null), store, LeaderboardKey.STRING)

    private suspend fun assertAlwaysFirst(board: Leaderboard<String>) = repeat(3) {
        assertEquals(1L, board.rank("alice").getOrThrow())
        assertEquals(1L, board.entry("alice").getOrThrow()?.rank)
        assertEquals(listOf(1L to "alice"), board.around("alice", 2).getOrThrow().map { it.rank to it.key })
    }

    @Test
    fun `the only player of a board is first on it, however often another server raises their score meanwhile`() = real {
        val database = Interleaved(database()) { elsewhere("UPDATE sculk_leaderboards SET score = score + 1") }
        val board = board(LeaderboardStore.sql(database).getOrThrow())
        board.record("alice", 1.0).getOrThrow()

        assertAlwaysFirst(board)
    }

    @Test
    fun `the only row of a plugin's own table is first, however often the plugin raises its score meanwhile`() = real {
        val database = Interleaved(database()) { elsewhere("UPDATE kills SET kills = kills + 1") }
        elsewhere("CREATE TABLE kills (uuid VARCHAR(36) PRIMARY KEY, kills INTEGER)")
        elsewhere("INSERT INTO kills VALUES ('alice', 1)")

        assertAlwaysFirst(board(LeaderboardStore.query(database, "kills", "uuid", "kills").getOrThrow()))
    }

    /** [inner], running [between] before every statement of a connection block after its first. */
    private class Interleaved(private val inner: Database, private val between: () -> Unit) : Database by inner {
        override suspend fun <R> connection(block: (Connection) -> R): SculkResult<R> = inner.connection { block(interleaved(it)) }

        private fun interleaved(connection: Connection): Connection {
            var prepared = 0
            return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                if (method.name == "prepareStatement" && prepared++ > 0) between()
                try {
                    method.invoke(connection, *(args ?: emptyArray()))
                } catch (error: InvocationTargetException) {
                    throw error.targetException
                }
            } as Connection
        }
    }
}
