package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.map
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds

/**
 * SQLite with no skipping insert, so [Repository.insertIfAbsent] takes the plain insert behind a
 * savepoint that MySQL and MariaDB take, on a real engine.
 */
object SavepointSqlite : DatabaseDriver by Sqlite {
    override val dialect: Dialect = object : Dialect by Sqlite.dialect {
        override fun insertIfAbsent(table: String, columns: List<String>): String? = null
    }

    fun file(path: Path): DatabaseSettings = Sqlite.file(path).with { driver = SavepointSqlite }
}

/** [Repository.insertIfAbsent] and [TransactionRetry.onConstraint] on real SQLite, both ways, and on the fake. */
class InsertIfAbsentTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }

    private val amount = field<Long>("amount")

    @AfterEach
    fun close() = scope.close()

    // Real time: SQLite's busy timeout and the pool's waits are wall-clock.
    private fun every(block: suspend CoroutineScope.(Database) -> Unit) = runTest {
        withContext(Dispatchers.Default) {
            block(Database.open(scope, Sqlite.file(directory.resolve("skipping.db"))).getOrThrow())
            block(Database.open(scope, SavepointSqlite.file(directory.resolve("savepoint.db"))).getOrThrow())
            block(FakeDatabase())
        }
    }

    @Test
    fun `a free key is added and a taken one changes nothing and is not a failure`() = every { database ->
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        assertTrue(ledger.insertIfAbsent(Entry(1, "steve", 5)).getOrThrow(), database.name)
        assertFalse(ledger.insertIfAbsent(Entry(1, "alex", 9)).getOrThrow())

        assertEquals(listOf(Entry(1, "steve", 5)), ledger.findAll().getOrThrow())
    }

    @Test
    fun `values a unique index holds count as taken`() = every { database ->
        val ledger = database.repository<Entry, Long>("ledger") { unique("account") }.getOrThrow()
        ledger.insert(Entry(1, "steve", 5)).getOrThrow()

        assertFalse(ledger.insertIfAbsent(Entry(2, "steve", 9)).getOrThrow(), database.name)
        assertEquals(1L, ledger.count().getOrThrow())
    }

    @Test
    fun `inside a transaction a taken key leaves the transaction to carry on and commit`() = every { database ->
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        ledger.insert(Entry(1, "steve", 5)).getOrThrow()

        val added = database.transaction {
            val first = ledger.insertIfAbsent(Entry(1, "steve", 99)).getOrThrow()
            val second = ledger.insertIfAbsent(Entry(2, "alex", 3)).getOrThrow()
            ledger.update(field<Long>("id") eq 1L, amount plus 1L).getOrThrow()
            listOf(first, second)
        }.getOrThrow()

        assertEquals(listOf(false, true), added, database.name)
        assertEquals(listOf(Entry(1, "steve", 6), Entry(2, "alex", 3)), ledger.findAll().getOrThrow().sortedBy { it.id })
    }

    private suspend fun ledger(settings: DatabaseSettings): Repository<Entry, Long> =
        Database.open(scope, settings).getOrThrow().repository<Entry, Long>("ledger").getOrThrow()

    @Test
    fun `of a hundred racing inserts of one key from two pools on one file, exactly one is added`() = runTest {
        withContext(Dispatchers.Default) {
            val files = listOf(Sqlite.file(directory.resolve("race.db")), SavepointSqlite.file(directory.resolve("race-savepoint.db")))
            for (settings in files) {
                val first = ledger(settings.with { name = "first" })
                val second = ledger(settings.with { name = "second" })

                val added = (1..100).map { attempt ->
                    val ledger = if (attempt % 2 == 0) first else second
                    async { ledger.insertIfAbsent(Entry(7, "racer-$attempt", attempt.toLong())).getOrThrow() }
                }.awaitAll()

                assertEquals(1, added.count { it }, settings.url)
                assertEquals(1L, second.count().getOrThrow())
            }
        }
    }

    @Test
    fun `a transaction that broke a constraint runs again only when onConstraint says so`() = every { database ->
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        ledger.insert(Entry(1, "steve", 5)).getOrThrow()
        // The first run inserts as if it had found no row, as a server does that lost the race to insert it.
        suspend fun addOne(runs: Int) =
            if (runs == 1) ledger.insert(Entry(1, "steve", 1)) else ledger.update(field<Long>("id") eq 1L, amount plus 1L).map { }

        var plain = 0
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, database.transaction { addOne(++plain).getOrThrow() })
        assertEquals(1, plain)

        var retried = 0
        val options = TransactionOptions(retry = TransactionRetry(maxAttempts = 3, initialBackoff = 1.milliseconds, onConstraint = true))
        database.transaction(options) { addOne(++retried).getOrThrow() }.getOrThrow()

        assertEquals(2, retried, database.name)
        assertEquals(Entry(1, "steve", 6), ledger.findById(1).getOrThrow())
    }
}
