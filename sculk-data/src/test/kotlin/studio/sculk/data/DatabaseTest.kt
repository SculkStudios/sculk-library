package studio.sculk.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class DatabaseTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val warnings = mutableListOf<String>()
    private val tick = Executors.newSingleThreadExecutor { Thread(it, "tick") }.asCoroutineDispatcher()

    @AfterEach
    fun close() {
        scope.close()
        tick.close()
    }

    // Real time throughout: the pool's waits and timeouts are wall-clock, not the test scheduler's.
    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun open(settings: DatabaseSettings = Sqlite.file(directory.resolve("data.db"))): Database =
        Database.open(scope, settings) { warnings += it.describe() }.getOrThrow()

    @Test
    fun `statements run on the database's threads and never on the caller's`() = real {
        RecordingSqlite.threads.clear()
        val database = open(RecordingSqlite.file(directory.resolve("recorded.db")))
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        withContext(tick) {
            ledger.insert(Entry(1, "steve", 5)).getOrThrow()
            database.transaction { ledger.findAll().getOrThrow() }.getOrThrow()
            assertEquals("tick", Thread.currentThread().name)
        }

        assertTrue(RecordingSqlite.threads.isNotEmpty())
        assertFalse("tick" in RecordingSqlite.threads, RecordingSqlite.threads.toString())
    }

    @Test
    fun `a caller waiting for the only connection suspends instead of blocking its thread`() = real {
        val database = open()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transaction = async { database.transaction { holding.complete(Unit).also { release.await() } } }
        holding.await()

        val waiting = async(tick) { ledger.count() }
        val tickStillRuns = async(tick) { "ran" }

        assertEquals("ran", tickStillRuns.await())
        assertFalse(waiting.isCompleted)
        release.complete(Unit)
        transaction.await().getOrThrow()
        assertEquals(0L, waiting.await().getOrThrow())
    }

    @Test
    fun `a caller that gets no connection in time is told so`() = real {
        val database = open(Sqlite.file(directory.resolve("data.db")).with { connectionTimeout = 300.milliseconds })
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transaction = async { database.transaction { holding.complete(Unit).also { release.await() } } }
        holding.await()

        val outcome = ledger.count()

        release.complete(Unit)
        transaction.await().getOrThrow()
        assertInstanceOf(SculkFailure.Timeout::class.java, outcome)
    }

    @Test
    fun `stats show the held connection, the caller waiting for it and the wait that ran out`() = real {
        val database = open(Sqlite.file(directory.resolve("data.db")).with { connectionTimeout = 500.milliseconds })
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        assertEquals(DatabaseStats(1, 0, 1, 0, 0, 0), database.stats())
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transaction = async { database.transaction { holding.complete(Unit).also { release.await() } } }
        holding.await()

        val waiter = async { ledger.count() }
        while (database.stats().waiting == 0) delay(5.milliseconds)
        val busy = database.stats()
        waiter.await()
        release.complete(Unit)
        transaction.await().getOrThrow()

        assertEquals(1, busy.active)
        assertEquals(0, busy.idle)
        assertEquals(1, busy.waiting)
        assertEquals(DatabaseStats(1, 0, 1, 0, exhausted = 1, retries = 0), database.stats())
        database.close()
        assertEquals(0, database.stats().idle)
    }

    @Test
    fun `the fake reports its one connection and the transactions queued behind it`() = real {
        val database = studio.sculk.data.testing.FakeDatabase()
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async { database.transaction { holding.complete(Unit).also { release.await() } } }
        holding.await()
        val second = async { database.transaction { } }
        while (database.stats().waiting == 0) delay(5.milliseconds)

        assertEquals(DatabaseStats(1, 1, 0, 1, 0, 0), database.stats())
        release.complete(Unit)
        first.await().getOrThrow()
        second.await().getOrThrow()
        assertEquals(DatabaseStats(1, 0, 1, 0, 0, 0), database.stats())
    }

    @Test
    fun `a transaction spanning two repositories commits both`() = real {
        val database = open()
        val accounts = database.repository<Account, String>("accounts").getOrThrow()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        database.transaction {
            accounts.insert(Account("steve", Coins(5), Rank.MEMBER, active = true, level = 1)).getOrThrow()
            ledger.insert(Entry(1, "steve", 5)).getOrThrow()
        }.getOrThrow()

        assertEquals(1L, accounts.count().getOrThrow())
        assertEquals(1L, ledger.count().getOrThrow())
    }

    @Test
    fun `a failed operation rolls the whole transaction back even when the block carries on`() = real {
        val database = open()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        ledger.insert(Entry(1, "steve", 5)).getOrThrow()

        val outcome = database.transaction {
            ledger.insert(Entry(2, "alex", 1))
            ledger.insert(Entry(1, "steve", 5))
            "carried on"
        }

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, outcome)
        assertEquals(1L, ledger.count().getOrThrow())
    }

    @Test
    fun `a block that throws rolls back and reports the failure it carried`() = real {
        val database = open()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        val thrown = database.transaction {
            ledger.insert(Entry(1, "steve", 5)).getOrThrow()
            error("no")
        }
        val failed = database.transaction {
            ledger.insert(Entry(2, "steve", 5)).getOrThrow()
            ledger.insert(Entry(2, "steve", 5)).getOrThrow()
        }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, thrown)
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, failed)
        assertEquals(0L, ledger.count().getOrThrow())
    }

    @Test
    fun `a cancelled transaction rolls back and frees its connection`() = real {
        val database = open()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        val written = CompletableDeferred<Unit>()
        val job = launch {
            database.transaction {
                ledger.insert(Entry(1, "steve", 5)).getOrThrow()
                written.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        written.await()

        job.cancelAndJoin()

        assertEquals(0L, ledger.count().getOrThrow())
    }

    @Test
    fun `a transaction inside another joins it`() = real {
        val database = open()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        val outcome = database.transaction {
            ledger.insert(Entry(1, "steve", 5)).getOrThrow()
            database.transaction { ledger.insert(Entry(1, "steve", 5)) }
            "outer carried on"
        }

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, outcome)
        assertEquals(0L, ledger.count().getOrThrow())
    }

    @Test
    fun `closing the scope closes the database and later calls say so`() = real {
        val database = open()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        scope.close()

        assertTrue(database.isClosed)
        assertInstanceOf(SculkFailure.Closed::class.java, ledger.count())
        assertInstanceOf(SculkFailure.Closed::class.java, database.transaction { })
    }

    @Test
    fun `a driver that is not installed is a missing integration`() = real {
        val absent = object : DatabaseDriver by Sqlite {
            override val driverClassName: String get() = "org.example.NoSuchDriver"
            override val library: String get() = "Example JDBC"
        }

        val outcome = Database.open(scope, Sqlite.file(directory.resolve("x.db")).with { driver = absent })

        assertEquals("Example JDBC", assertInstanceOf(SculkFailure.MissingIntegration::class.java, outcome).integration)
    }

    @Test
    fun `a database that cannot be reached fails to open`() = real {
        val outcome = Database.open(scope, Sqlite.file(directory.resolve("missing/dir/data.db")))

        assertInstanceOf(DatabaseFailure.ConnectionFailed::class.java, outcome)
    }

    @Serializable
    data class PlayerV1(@Id val id: String, val coins: Int, val title: String? = null)

    @Serializable
    data class PlayerV2(@Id val id: String, val coins: Int, val name: String = "", val kills: Int = 0, val tag: String? = null)

    @Test
    fun `a new property adds a column, old rows read its default, and a rename is warned about`() = real {
        val database = open()
        database.repository<PlayerV1, String>("players").getOrThrow().insert(PlayerV1("steve", 5, "Sir")).getOrThrow()

        val players = database.repository<PlayerV2, String>("players").getOrThrow()

        assertEquals(1, warnings.size, warnings.toString())
        assertTrue("title" in warnings.single() && "name" in warnings.single(), warnings.toString())
        players.upsert(PlayerV2("alex", 1, "Alex", kills = 2, tag = "x")).getOrThrow()
        assertEquals(PlayerV2("alex", 1, "Alex", kills = 2, tag = "x"), players.findById("alex").getOrThrow())
        assertEquals(PlayerV2("steve", 5), players.findById("steve").getOrThrow())
    }

    private val scripts = listOf(
        MigrationScript.parse(1, "create players", "CREATE TABLE players (id TEXT PRIMARY KEY, coins INTEGER NOT NULL);"),
        MigrationScript.parse(2, "seed", "INSERT INTO players VALUES ('steve', 5); INSERT INTO players VALUES ('alex', 7);"),
    )

    @Test
    fun `two servers migrating one SQLite file at once apply each script exactly once`() = real {
        val first = open()
        val second = Database.open(scope, Sqlite.file(directory.resolve("data.db"))).getOrThrow()

        val reports = listOf(async { first.migrate(scripts) }, async { second.migrate(scripts) }).map { it.await().getOrThrow() }

        assertEquals(listOf(1, 2), reports.flatMap { it.applied }.sorted())
        assertEquals(listOf(2, 2), reports.map { it.version })
        assertEquals(2L, first.repository<PlayerV1, String>("players").getOrThrow().count().getOrThrow())
    }

    @Test
    fun `a script that fails on SQLite rolls back whole and runs again once fixed`() = real {
        val database = open()
        val broken = MigrationScript.parse(3, "bonus", "UPDATE players SET coins = coins + 1; UPDATE nowhere SET x = 1;")
        database.migrate(scripts).getOrThrow()

        val failed = database.migrate(scripts + broken)

        assertInstanceOf(DatabaseFailure.QueryFailed::class.java, failed)
        val players = database.repository<PlayerV1, String>("players").getOrThrow()
        assertEquals(5, players.findById("steve").getOrThrow()?.coins)
        val fixed = MigrationScript.parse(3, "bonus", "UPDATE players SET coins = coins + 1;")
        assertEquals(listOf(3), database.migrate(scripts + fixed).getOrThrow().applied)
        assertEquals(6, players.findById("steve").getOrThrow()?.coins)
    }

    @Test
    fun `migrate refuses to run inside a transaction`() = real {
        val database = open()

        val outcome = database.transaction { database.migrate(scripts) }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, outcome)
    }

    @Test
    fun `of a hundred concurrent guarded withdrawals of 60 from 100 exactly one succeeds`() = real {
        val database = open()
        val accounts = database.repository<Account, String>("accounts").getOrThrow()
        accounts.insert(Account("steve", Coins(100), Rank.MEMBER, active = true, level = 1)).getOrThrow()
        val id = field<String>("id")
        val balance = field<Coins>("balance")

        val spent = (1..100).map {
            async { accounts.update((id eq "steve") and (balance ge Coins(60)), balance minus Coins(60)).getOrThrow() }
        }.awaitAll()

        assertEquals(1, spent.sum())
        assertEquals(Coins(40), accounts.findById("steve").getOrThrow()?.balance)
    }

    @Test
    fun `a write whose caller is cancelled mid-statement still completes and reports that it committed`() = real {
        val database = open(RecordingSqlite.file(directory.resolve("cancelled.db")))
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        RecordingSqlite.beforeStatement = {
            started.countDown()
            release.await()
        }
        val outcome = CompletableDeferred<SculkResult<Unit>>()
        val caller = launch { outcome.complete(ledger.insert(Entry(1, "steve", 60))) }
        try {
            withContext(Dispatchers.IO) { started.await() }
            caller.cancel()
        } finally {
            RecordingSqlite.beforeStatement = null
            release.countDown()
        }
        caller.join()

        assertTrue(outcome.isCompleted, "the caller was told nothing about a write that committed")
        outcome.await().getOrThrow()
        assertEquals(1L, ledger.count().getOrThrow())
    }

    @Test
    fun `every repository statement carries the configured query timeout`() = real {
        val database = open(RecordingSqlite.file(directory.resolve("bounded.db")).with { queryTimeout = 7.seconds })
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        RecordingSqlite.queryTimeouts.clear()

        ledger.insert(Entry(1, "steve", 60)).getOrThrow()
        ledger.findById(1).getOrThrow()
        ledger.update(field<Long>("id") eq 1, field<Long>("amount") minus 10).getOrThrow()

        assertEquals(listOf(7, 7, 7), RecordingSqlite.queryTimeouts.toList())
    }

    @Test
    fun `a locking select outside a transaction is refused`() = real {
        val accounts = open().repository<Account, String>("accounts").getOrThrow()

        assertThrows<IllegalStateException> { accounts.select(Query.all().forUpdate()) }
    }

    @Test
    fun `a connection block runs SQL inside the transaction and rolls back with it`() = real {
        val database = open()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        val outcome = database.transaction {
            database.connection { connection ->
                connection.prepareStatement("INSERT INTO ledger (id, account, amount) VALUES (?, ?, ?)").use { statement ->
                    statement.setLong(1, 1)
                    statement.setString(2, "steve")
                    statement.setLong(3, 5)
                    statement.executeUpdate()
                }
            }.getOrThrow()
            assertEquals(1L, ledger.count().getOrThrow())
            error("changed my mind")
        }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, outcome)
        assertEquals(0L, ledger.count().getOrThrow())
        val total = database.connection { connection ->
            connection.createStatement().use {
                it.executeQuery("SELECT COUNT(*) FROM ledger").use { rows ->
                    rows.next() &&
                        rows.getLong(1) == 0L
                }
            }
        }
        assertEquals(SculkResult.success(true), total)
    }

    @Test
    fun `a lent connection refuses what the pool owns and everything once the block returns`() = real {
        val database = open()
        var kept: java.sql.Connection? = null
        var keptStatement: java.sql.Statement? = null

        val refused = database.connection { connection ->
            kept = connection
            keptStatement = connection.createStatement()
            listOf<(java.sql.Connection) -> Unit>(
                { it.close() },
                { it.commit() },
                { it.rollback() },
                { it.autoCommit = false },
                { it.isReadOnly = true },
                { it.transactionIsolation = java.sql.Connection.TRANSACTION_READ_UNCOMMITTED },
                { it.unwrap(java.sql.Connection::class.java) },
            ).count { call -> runCatching { call(connection) }.exceptionOrNull() is java.sql.SQLException }
        }.getOrThrow()

        assertEquals(7, refused)
        assertThrows<java.sql.SQLException> { kept?.createStatement() }
        assertThrows<java.sql.SQLException> { keptStatement?.executeQuery("SELECT 1") }
        assertThrows<java.sql.SQLException> { keptStatement?.connection }
        database.connection { it.createStatement().use { statement -> statement.execute("SELECT 1") } }.getOrThrow()
    }

    @Test
    fun `a statement from a connection block carries the query timeout and a broken one is a typed failure`() = real {
        val database = open(RecordingSqlite.file(directory.resolve("lent.db")).with { queryTimeout = 7.seconds })
        RecordingSqlite.queryTimeouts.clear()

        val broken = database.connection { connection ->
            connection.prepareStatement("SELECT 1").use { it.execute() }
            connection.prepareStatement("SELECT 2").use { it.execute() }
            connection.createStatement().use { it.execute("SELEKT nothing") }
        }

        assertInstanceOf(DatabaseFailure.QueryFailed::class.java, broken)
        assertEquals(listOf(7, 7), RecordingSqlite.queryTimeouts.toList())
    }

    @Test
    fun `the fake refuses a connection block instead of pretending to run SQL`() = real {
        val outcome = studio.sculk.data.testing.FakeDatabase().connection { "never" }

        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, outcome)
    }

    @Test
    fun `result set metadata from a connection block on SQLite is metadata and leads nowhere`() = real {
        val database = open()

        val columns = database.connection { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT 1 AS one, 'a' AS two").use { result ->
                    val metadata = result.metaData
                    assertFalse(metadata is java.sql.ResultSet, "the metadata must not be castable to the result set behind it")
                    (1..metadata.columnCount).map(metadata::getColumnLabel)
                }
            }
        }.getOrThrow()

        assertEquals(listOf("one", "two"), columns)
    }
}
