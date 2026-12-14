package studio.sculk.data.engines

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.testcontainers.mariadb.MariaDBContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import studio.sculk.Secret
import studio.sculk.data.Database
import studio.sculk.data.DatabaseSettings
import studio.sculk.data.mariadb.MariaDb
import studio.sculk.data.mysql.MySql
import studio.sculk.data.postgres.Postgres
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.getOrThrow
import studio.sculk.leaderboard.Leaderboard
import studio.sculk.leaderboard.LeaderboardKey
import studio.sculk.leaderboard.LeaderboardSettings
import studio.sculk.leaderboard.LeaderboardStore
import studio.sculk.leaderboard.LeaderboardStoreContract
import studio.sculk.leaderboard.TieOrder
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.deleteRecursively

/**
 * The leaderboard store contract, and the query store over a plugin's own table, on one real engine.
 * Each test gets its own leaderboard table, so tests never see each other's boards.
 */
abstract class LeaderboardEngineContract : LeaderboardStoreContract() {
    private val table = "boards_${tables.incrementAndGet()}"
    private var database: Database? = null

    /** How to reach the engine, which the subclass started before its first test. */
    protected abstract fun settings(): DatabaseSettings

    /** The member column's type in the plugin's own table: PostgreSQL keeps players in a `uuid` column. */
    protected open val memberType: String = "VARCHAR(36)"

    protected suspend fun database(): Database = database ?: Database.open(scope, settings()).getOrThrow().also { database = it }

    override suspend fun store(): LeaderboardStore = LeaderboardStore.sql(database(), table).getOrThrow()

    @Test
    fun `a query store ranks a plugin's own table by votes, then the latest vote, then key`() = real {
        val votes = "votes_${tables.incrementAndGet()}"
        val ids = (1..4).map { UUID(0, it.toLong()) }
        database().connection { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE $votes (uuid $memberType PRIMARY KEY, votes INTEGER, last_vote BIGINT)")
                statement.execute("CREATE INDEX ${votes}_rank ON $votes (votes, last_vote, uuid)")
                statement.execute(
                    "INSERT INTO $votes VALUES ('${ids[0]}', 5, 100), ('${ids[1]}', 5, 200), ('${ids[2]}', 9, 50), " +
                        "('${ids[3]}', 5, 200)",
                )
            }
        }.getOrThrow()
        val store = LeaderboardStore.query(database(), votes, "uuid", "votes", time = "last_vote").getOrThrow()
        val board = Leaderboard.open(
            scope,
            LeaderboardSettings("votes", refreshEvery = null, ties = TieOrder.LATEST_FIRST),
            store,
            LeaderboardKey.UUID,
            clock = clock,
        )
        assertEquals(listOf(ids[2], ids[3], ids[1], ids[0]), board.top(10).getOrThrow().map { it.key })
        assertEquals(3L, board.rank(ids[1]).getOrThrow())
        assertEquals(listOf(ids[3], ids[1], ids[0]), board.around(ids[1], 1).getOrThrow().map { it.key })
    }

    @Test
    fun `a query store above a score ranks only the rows above it and carries each row's name`() = real {
        val votes = "votes_${tables.incrementAndGet()}"
        val ids = (1..4).map { UUID(0, it.toLong()) }
        database().connection { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE $votes (uuid $memberType PRIMARY KEY, votes INTEGER, last_name VARCHAR(16))")
                statement.execute(
                    "INSERT INTO $votes VALUES ('${ids[0]}', 0, 'Zero'), ('${ids[1]}', 3, 'Steve'), ('${ids[2]}', 7, NULL), " +
                        "('${ids[3]}', -2, 'Below')",
                )
            }
        }.getOrThrow()
        val store = LeaderboardStore.query(database(), votes, "uuid", "votes", name = "last_name", scoreAbove = 0.0).getOrThrow()
        val board = Leaderboard.open(scope, LeaderboardSettings("votes", refreshEvery = null), store, LeaderboardKey.UUID, clock = clock)

        val top = board.top(10).getOrThrow()
        assertEquals(listOf(ids[2] to null, ids[1] to "Steve"), top.map { it.key to it.name })
        assertEquals(2L, board.size().getOrThrow())
        assertEquals(null, board.rank(ids[0]).getOrThrow())
    }

    private companion object {
        val tables = AtomicInteger()
    }
}

class SqliteLeaderboardTest : LeaderboardEngineContract() {
    override fun settings(): DatabaseSettings = Sqlite.file(directory.resolve("leaderboards.db"))

    companion object {
        private val directory = Files.createTempDirectory("sculk-sqlite-leaderboards")

        @JvmStatic
        @AfterAll
        @OptIn(kotlin.io.path.ExperimentalPathApi::class)
        fun stop() = directory.deleteRecursively()
    }
}

class MySqlLeaderboardTest : LeaderboardEngineContract() {
    override fun settings(): DatabaseSettings = MySql.server(
        container.host,
        container.databaseName,
        container.username,
        Secret(container.password),
        port = container.getMappedPort(MYSQL_PORT),
        maximumPoolSize = 4,
    ).getOrThrow()

    companion object {
        private val container = MySQLContainer(Images.MYSQL)

        @JvmStatic
        @BeforeAll
        fun start() = container.start()

        @JvmStatic
        @AfterAll
        fun stop() = container.stop()
    }
}

class MariaDbLeaderboardTest : LeaderboardEngineContract() {
    override fun settings(): DatabaseSettings = MariaDb.server(
        container.host,
        container.databaseName,
        container.username,
        Secret(container.password),
        port = container.getMappedPort(MYSQL_PORT),
        maximumPoolSize = 4,
    ).getOrThrow()

    companion object {
        private val container = MariaDBContainer(Images.MARIADB)

        @JvmStatic
        @BeforeAll
        fun start() = container.start()

        @JvmStatic
        @AfterAll
        fun stop() = container.stop()
    }
}

class PostgresLeaderboardTest : LeaderboardEngineContract() {
    override val memberType: String = "UUID"

    override fun settings(): DatabaseSettings = Postgres.server(
        container.host,
        container.databaseName,
        container.username,
        Secret(container.password),
        port = container.getMappedPort(POSTGRES_PORT),
        maximumPoolSize = 4,
    ).getOrThrow()

    @Test
    fun `a query store reads the member type from its own schema, not a same-named table in another`() = real {
        val id = UUID(0, 7)
        database().connection { connection ->
            connection.createStatement().use { statement ->
                // Sorts before public, where a lookup across every schema would find it first.
                statement.execute("CREATE SCHEMA aaa_shadow")
                statement.execute("CREATE TABLE aaa_shadow.votes_shadowed (uuid INTEGER PRIMARY KEY, votes INTEGER)")
                statement.execute("CREATE TABLE votes_shadowed (uuid UUID PRIMARY KEY, votes INTEGER)")
                statement.execute("INSERT INTO votes_shadowed VALUES ('$id', 3)")
            }
        }.getOrThrow()

        val store = LeaderboardStore.query(database(), "votes_shadowed", "uuid", "votes").getOrThrow()

        assertEquals(3.0, store.score("votes", "all", id.toString()).getOrThrow())
    }

    companion object {
        private val container = PostgreSQLContainer(Images.POSTGRES)

        @JvmStatic
        @BeforeAll
        fun start() = container.start()

        @JvmStatic
        @AfterAll
        fun stop() = container.stop()
    }
}
