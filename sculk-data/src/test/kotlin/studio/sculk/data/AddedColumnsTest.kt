package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.data.ColumnFill.Source.BACKFILL
import studio.sculk.data.ColumnFill.Source.DEFAULT
import studio.sculk.data.ColumnFill.Source.LEFT_NULL
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.execution.SculkScope
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.Connection
import java.sql.Driver
import java.sql.DriverPropertyInfo
import java.sql.SQLException
import java.sql.Types
import java.util.Properties
import java.util.logging.Logger

@Serializable
data class RewardPlayerV1(@Id val uuid: String, val totalVotes: Long = 0)

@Serializable
data class RewardPlayer(
    @Id val uuid: String,
    val totalVotes: Long = 0,
    val firstVoteRewarded: Boolean = false,
    val streak: Int = 0,
    val tag: String = "new",
)

@Serializable
data class TieredPlayer(@Id val uuid: String, val totalVotes: Long = 0, val tier: Long)

@Serializable
data class NotedPlayer(@Id val uuid: String, val totalVotes: Long = 0, val note: String? = null)

/** SQLite run as an engine whose schema changes commit one by one, whose updates fail while [stopped]. */
object InterruptedSqlite : DatabaseDriver {
    @Volatile
    var stopped: Boolean = false

    override val dialect: Dialect = object : Dialect by Sqlite.dialect {
        override val transactionalDdl: Boolean get() = false
    }

    override val driverClassName: String get() = InterruptingDriver::class.java.name

    override val library: String get() = "interrupted SQLite"

    override fun prepare(settings: DatabaseSettings): DatabaseSettings = Sqlite.prepare(settings)

    fun file(path: Path): DatabaseSettings = Sqlite.file(path).with {
        driver = InterruptedSqlite
        url = "jdbc:interrupted:${path.toAbsolutePath()}"
    }
}

class InterruptingDriver : Driver {
    private val sqlite = Class.forName("org.sqlite.JDBC").getDeclaredConstructor().newInstance() as Driver

    override fun connect(url: String, info: Properties): Connection? {
        if (!acceptsURL(url)) return null
        val connection = sqlite.connect("jdbc:sqlite:" + url.removePrefix(PREFIX), info) ?: return null
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
            val sql = args?.firstOrNull() as? String
            if (InterruptedSqlite.stopped && method.name == "prepareStatement" && sql?.startsWith("UPDATE") == true) {
                throw SQLException("The server stopped.")
            }
            try {
                method.invoke(connection, *(args ?: emptyArray()))
            } catch (error: InvocationTargetException) {
                throw error.targetException
            }
        } as Connection
    }

    override fun acceptsURL(url: String): Boolean = url.startsWith(PREFIX)

    override fun getPropertyInfo(url: String, info: Properties): Array<DriverPropertyInfo> = emptyArray()

    override fun getMajorVersion(): Int = 1

    override fun getMinorVersion(): Int = 0

    override fun jdbcCompliant(): Boolean = false

    override fun getParentLogger(): Logger = Logger.getLogger("interrupted")

    private companion object {
        const val PREFIX = "jdbc:interrupted:"
    }
}

class AddedColumnsTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }

    private val rewarded = field<Boolean>("firstVoteRewarded")
    private val rewardedFromVotes = Backfill.of(caseWhen(field<Long>("totalVotes") gt 0L, rewarded setTo true, rewarded setTo false))
    private val backfilled = RepositoryOptions(backfills = listOf(rewardedFromVotes))

    @AfterEach
    fun close() {
        InterruptedSqlite.stopped = false
        scope.close()
    }

    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun open(): Database = Database.open(scope, Sqlite.file(directory.resolve("data-${System.nanoTime()}.db"))).getOrThrow()

    private suspend fun Database.sql(vararg statements: String) {
        connection { connection -> connection.createStatement().use { statement -> statements.forEach(statement::executeUpdate) } }
            .getOrThrow()
    }

    private suspend fun Database.long(query: String): Long = connection { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(query).use { rows ->
                rows.next()
                rows.getLong(1)
            }
        }
    }.getOrThrow()

    private suspend fun Database.oldPlayers() {
        repository<RewardPlayerV1, String>("players").getOrThrow()
            .insertAll(listOf(RewardPlayerV1("a", 0), RewardPlayerV1("b", 3))).getOrThrow()
    }

    @Test
    fun `a backfill gives the rows already there a value derived from another column, and later inserts the default`() = real {
        val database = open()
        database.oldPlayers()

        val plan = database.plan<RewardPlayer, String>("players", backfilled).getOrThrow()
        val players = database.repository<RewardPlayer, String>("players", backfilled).getOrThrow()
        database.sql("INSERT INTO players (uuid, totalVotes) VALUES ('c', 7)")

        assertEquals(
            listOf(ColumnFill("firstVoteRewarded", BACKFILL), ColumnFill("streak", DEFAULT), ColumnFill("tag", DEFAULT)),
            plan.filledColumns,
        )
        val update = plan.statements.single { it.startsWith("UPDATE") }
        assertTrue(update.startsWith("""UPDATE `players` SET `firstVoteRewarded` = CASE WHEN """) && "WHERE" !in update, update)
        assertEquals(RewardPlayer("a", 0, firstVoteRewarded = false), players.findById("a").getOrThrow())
        assertEquals(RewardPlayer("b", 3, firstVoteRewarded = true), players.findById("b").getOrThrow())
        assertEquals(RewardPlayer("c", 7, firstVoteRewarded = false), players.findById("c").getOrThrow())
        assertFalse(checkNotNull(database.inspect("players").getOrThrow()?.column("firstVoteRewarded")).isNullable)
        assertTrue(database.plan<RewardPlayer, String>("players", backfilled).getOrThrow().isCurrent)
    }

    @Test
    fun `added columns left nullable keep their nulls for the plugin's own migration, on this start and every later one`() = real {
        val database = open()
        database.oldPlayers()
        val nullable = RepositoryOptions(addedColumns = AddedColumns.NULLABLE, backfills = listOf(rewardedFromVotes))

        val plan = database.plan<RewardPlayer, String>("players", nullable).getOrThrow()
        val players = database.repository<RewardPlayer, String>("players", nullable).getOrThrow()
        database.sql("INSERT INTO players (uuid, totalVotes) VALUES ('c', 7)")

        assertEquals(listOf("firstVoteRewarded", "streak", "tag").map { ColumnFill(it, LEFT_NULL) }, plan.filledColumns)
        assertTrue(plan.statements.none { it.startsWith("UPDATE") || "DEFAULT" in it }, plan.toString())
        assertEquals(3L, database.long("SELECT COUNT(*) FROM players WHERE firstVoteRewarded IS NULL AND streak IS NULL AND tag IS NULL"))
        assertEquals(RewardPlayer("b", 3), players.findById("b").getOrThrow())
        database.sql("UPDATE players SET firstVoteRewarded = (totalVotes > 0) WHERE firstVoteRewarded IS NULL")
        val again = database.plan<RewardPlayer, String>("players", nullable).getOrThrow()
        database.repository<RewardPlayer, String>("players", nullable).getOrThrow()
        assertTrue(again.isCurrent, again.toString())
        assertEquals(3L, database.long("SELECT COUNT(*) FROM players WHERE streak IS NULL"))
        assertEquals(1L, database.long("SELECT firstVoteRewarded FROM players WHERE uuid = 'b'"))
    }

    @Test
    fun `one column left null by its backfill keeps its nulls while the others take their defaults`() = real {
        val database = open()
        database.oldPlayers()
        val options = RepositoryOptions(backfills = listOf(Backfill.leaveNull("firstVoteRewarded")))

        database.repository<RewardPlayer, String>("players", options).getOrThrow()

        assertEquals(2L, database.long("SELECT COUNT(*) FROM players WHERE firstVoteRewarded IS NULL AND streak = 0 AND tag = 'new'"))
        assertTrue(database.plan<RewardPlayer, String>("players", options).getOrThrow().isCurrent)
    }

    @Test
    fun `a server stopped after adding a backfilled column backfills the nulls on its next start, never leaving the default`() = real {
        val database = Database.open(scope, InterruptedSqlite.file(directory.resolve("interrupted.db"))).getOrThrow()
        database.oldPlayers()
        val plan = database.plan<RewardPlayer, String>("players", backfilled).getOrThrow()

        InterruptedSqlite.stopped = true
        val stopped = database.repository<RewardPlayer, String>("players", backfilled)
        InterruptedSqlite.stopped = false
        val resumed = database.plan<RewardPlayer, String>("players", backfilled).getOrThrow()
        val players = database.repository<RewardPlayer, String>("players", backfilled).getOrThrow()

        assertEquals("""ALTER TABLE `players` ADD COLUMN `firstVoteRewarded` INTEGER""", plan.statements.first())
        assertTrue(plan.statements.single { it.startsWith("UPDATE") }.endsWith("""WHERE `firstVoteRewarded` IS NULL"""), plan.toString())
        assertNull(stopped.getOrNull())
        assertEquals(listOf(ColumnFill("firstVoteRewarded", BACKFILL)), resumed.filledColumns)
        assertEquals(RewardPlayer("a", 0, firstVoteRewarded = false), players.findById("a").getOrThrow())
        assertEquals(RewardPlayer("b", 3, firstVoteRewarded = true), players.findById("b").getOrThrow())
        assertEquals(0L, database.long("SELECT COUNT(*) FROM players WHERE firstVoteRewarded IS NULL"))
        assertTrue(database.plan<RewardPlayer, String>("players", backfilled).getOrThrow().isCurrent)
    }

    @Test
    fun `a backfilled column on a non-transactional engine declares its default only after every row is filled`() {
        val schema = EntitySchema.of(serializer<RewardPlayer>(), String.serializer(), "players")
        val statements = Statements(oneByOne, schema)
        val old = listOf(
            ColumnShape("uuid", Types.VARCHAR, "TEXT", isNullable = false, default = null),
            ColumnShape("totalVotes", Types.BIGINT, "BIGINT", isNullable = false, default = null),
        )
        val added = listOf(
            ColumnShape("streak", Types.INTEGER, "INTEGER", isNullable = false, default = "0"),
            ColumnShape("tag", Types.VARCHAR, "TEXT", isNullable = false, default = "'new'"),
        )
        fun shape(rewarded: ColumnShape?) = TableShape("players", old + listOfNotNull(rewarded) + added, listOf("uuid"), emptyList())
        fun plan(shape: TableShape, nulls: Boolean) = SchemaMigrator.plan(shape, schema, statements, backfilled, rows(nulls)).plan
        val bare = ColumnShape("firstVoteRewarded", Types.BOOLEAN, "BOOLEAN", isNullable = true, default = null)
        val update = """UPDATE "players" SET "firstVoteRewarded" = CASE WHEN "totalVotes" > ? THEN ? ELSE ? END """ +
            """WHERE "firstVoteRewarded" IS NULL"""
        val setDefault = """ALTER TABLE "players" ALTER COLUMN "firstVoteRewarded" SET DEFAULT FALSE"""

        val fresh = plan(TableShape("players", old, listOf("uuid"), emptyList()), nulls = false)
        val afterAdding = plan(shape(bare), nulls = true)
        val afterFilling = plan(shape(bare), nulls = false)
        val done = plan(shape(ColumnShape("firstVoteRewarded", Types.BOOLEAN, "BOOLEAN", isNullable = true, default = "FALSE")), false)

        assertEquals(
            listOf(
                """ALTER TABLE "players" ADD COLUMN "firstVoteRewarded" BOOLEAN""",
                """ALTER TABLE "players" ADD COLUMN "streak" INTEGER NOT NULL DEFAULT 0""",
                """ALTER TABLE "players" ADD COLUMN "tag" TEXT NOT NULL DEFAULT 'new'""",
                update,
                setDefault,
            ),
            fresh.statements,
        )
        assertEquals(listOf(update, setDefault), afterAdding.statements)
        assertEquals(listOf(ColumnFill("firstVoteRewarded", BACKFILL)), afterAdding.filledColumns)
        assertEquals(listOf(setDefault), afterFilling.statements)
        assertFalse(afterFilling.isCurrent)
        assertTrue(done.isCurrent, done.toString())
    }

    @Test
    fun `a required property with a backfill is added to a table with rows, from the trusted SQL escape hatch`() = real {
        val database = open()
        database.repository<RewardPlayerV1, String>("players").getOrThrow()
            .insertAll(listOf(RewardPlayerV1("a", 4), RewardPlayerV1("b", 31))).getOrThrow()
        val options = RepositoryOptions(backfills = listOf(Backfill.sql("tier", "\"totalVotes\" / 10")))

        val players = database.repository<TieredPlayer, String>("players", options).getOrThrow()

        assertEquals(TieredPlayer("a", 4, tier = 0), players.findById("a").getOrThrow())
        assertEquals(TieredPlayer("b", 31, tier = 3), players.findById("b").getOrThrow())
    }

    @Test
    fun `a backfill the entity cannot take throws, and one reading a column the same change adds is refused`() = real {
        val database = open()
        database.oldPlayers()
        suspend fun refusal(backfill: Backfill): Throwable? = runCatching {
            database.repository<RewardPlayer, String>("players", RepositoryOptions(backfills = listOf(backfill)))
        }.exceptionOrNull()

        assertInstanceOf(IllegalArgumentException::class.java, refusal(Backfill.leaveNull("nope")))
        assertInstanceOf(IllegalArgumentException::class.java, refusal(Backfill.sql("uuid", "'x'")))
        assertInstanceOf(IllegalArgumentException::class.java, refusal(Backfill.of(field<Int>("streak") plus 1)))
        val nullable = runCatching {
            database.repository<NotedPlayer, String>("noted", RepositoryOptions(backfills = listOf(Backfill.sql("note", "'x'"))))
        }.exceptionOrNull()
        assertInstanceOf(IllegalArgumentException::class.java, nullable)
        val twice = RepositoryOptions(backfills = listOf(rewardedFromVotes, Backfill.leaveNull("firstVoteRewarded")))
        val repeated = runCatching { database.plan<RewardPlayer, String>("players", twice) }.exceptionOrNull()
        assertInstanceOf(IllegalArgumentException::class.java, repeated)

        val readsAdded = Backfill.of(caseWhen(field<Int>("streak") gt 0, rewarded setTo true, rewarded setTo false))
        val refused = database.repository<RewardPlayer, String>("players", RepositoryOptions(backfills = listOf(readsAdded)))

        val reasons = assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, refused).reasons
        assertTrue(reasons.single().let { "firstVoteRewarded" in it && "streak" in it }, reasons.toString())
        assertNull(database.inspect("players").getOrThrow()?.column("streak"))
    }

    @Test
    fun `a text column with a default bounded for a later index keeps the property's default`() {
        val schema = EntitySchema.of(serializer<RewardPlayer>(), String.serializer(), "players").withIndexes(tableIndexes { index("tag") })
        val shape = TableShape(
            "players",
            listOf(
                ColumnShape("uuid", Types.VARCHAR, "VARCHAR", isNullable = false, default = null),
                ColumnShape("totalVotes", Types.BIGINT, "BIGINT", isNullable = false, default = null),
                ColumnShape("firstVoteRewarded", Types.BOOLEAN, "BOOLEAN", isNullable = false, default = "FALSE"),
                ColumnShape("streak", Types.INTEGER, "INT", isNullable = false, default = "0"),
                ColumnShape("tag", Types.LONGVARCHAR, "TEXT", isNullable = false, default = "_utf8mb4\\'new\\'"),
            ),
            listOf("uuid"),
            emptyList(),
        )

        val plan = SchemaMigrator.plan(shape, schema, Statements(mysqlLike, schema), RepositoryOptions.DEFAULT, rows(nulls = false)).plan

        assertEquals(
            listOf(
                """ALTER TABLE "players" MODIFY COLUMN "tag" VARCHAR(255) NOT NULL DEFAULT 'new'""",
                """CREATE INDEX "players_tag_idx" ON "players" ("tag")""",
            ),
            plan.statements,
        )
        assertTrue(plan.refusals.isEmpty(), plan.toString())
    }

    private val mysqlLike = object : Dialect by AnsiDialect {
        override val transactionalDdl: Boolean get() = false

        override fun columnType(type: ColumnType, key: Boolean): String = if (key && type == ColumnType.TEXT) "VARCHAR(255)" else type.name

        override fun modifyColumn(table: String, column: String, definition: String): String =
            "ALTER TABLE ${quote(table)} MODIFY COLUMN ${quote(column)} $definition"
    }

    // An engine whose schema changes commit one by one, as MySQL and MariaDB do.
    private val oneByOne = object : Dialect by AnsiDialect {
        override val transactionalDdl: Boolean get() = false
    }

    private fun rows(nulls: Boolean) = object : SchemaMigrator.Rows {
        override fun any(): Boolean = true

        override fun several(): Boolean = true

        override fun repeated(columns: List<Column>): List<Any?>? = null

        override fun overlong(column: Column): Boolean = false

        override fun nulls(column: Column): Boolean = nulls
    }
}
