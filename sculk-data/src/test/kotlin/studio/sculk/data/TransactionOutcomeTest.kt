package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import java.sql.SQLException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What a transaction reports is what the database holds, however its begin, commit, rollback or clean-up went. */
class TransactionOutcomeTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val id = field<Long>("id")
    private val amount = field<Long>("amount")
    private val retry = TransactionOptions(retry = TransactionRetry(maxAttempts = 3, initialBackoff = 1.milliseconds))

    @AfterEach
    fun close() {
        RecordingSqlite.beforeCall = null
        RecordingSqlite.afterCall = null
        scope.close()
    }

    // Real time: the deadline, the pool's waits and SQLite's busy timeout are wall-clock.
    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private fun both(block: suspend CoroutineScope.(Database) -> Unit) = real {
        block(Database.open(scope, Sqlite.file(directory.resolve("data.db"))).getOrThrow())
        block(FakeDatabase())
    }

    private suspend fun recorded(): Database = Database.open(scope, RecordingSqlite.file(directory.resolve("recorded.db"))).getOrThrow()

    private suspend fun ledger(database: Database): Repository<Entry, Long> =
        database.repository<Entry, Long>("ledger").getOrThrow().also { it.insert(Entry(1, "steve", 100)).getOrThrow() }

    private suspend fun Repository<Entry, Long>.balance(): Long? = findById(1).getOrThrow()?.amount

    private fun busy() = SQLException("[SQLITE_BUSY] The database file is locked", null, SQLITE_BUSY)

    // sqlite-jdbc's commit() commits and then begins the next transaction, so this is that BEGIN finding the file locked.
    private fun refuseBeginAfterCommit() {
        RecordingSqlite.afterCall = { call -> if (call == "commit") throw busy() }
    }

    @Test
    fun `a transaction that committed is not run again because the driver could not begin the next one`() = real {
        val database = recorded()
        val ledger = ledger(database)
        val runs = AtomicInteger()
        refuseBeginAfterCommit()

        val outcome = database.transaction(retry) {
            runs.incrementAndGet()
            ledger.update(id eq 1L, amount plus 10L).getOrThrow()
        }
        RecordingSqlite.afterCall = null

        assertEquals(SculkResult.success(1), outcome)
        assertEquals(1, runs.get())
        assertEquals(110L, ledger.balance())
    }

    @Test
    fun `a batch or a new table that committed is reported as committed whatever the driver does next`() = real {
        val database = recorded()
        val ledger = ledger(database)
        refuseBeginAfterCommit()

        val batch = ledger.insertAll(listOf(Entry(2, "alex", 1), Entry(3, "bob", 1)))
        val opened = database.repository<Entry, Long>("archive", RepositoryOptions(indexes = tableIndexes { index("account") }))
        val migrated = database.migrate(listOf(MigrationScript(1, "seed", listOf("INSERT INTO ledger VALUES (4, 'eve', 1)"))))
        RecordingSqlite.afterCall = null

        assertEquals(SculkResult.ok(), batch)
        assertInstanceOf(SculkResult.Success::class.java, opened)
        assertEquals(listOf(1), migrated.getOrThrow().applied)
        assertEquals(4L, ledger.count().getOrThrow())
    }

    @Test
    fun `a commit the engine refused as a conflict is rolled back and run again once`() = real {
        val database = recorded()
        val ledger = ledger(database)
        val armed = AtomicBoolean()
        RecordingSqlite.beforeCall = { call ->
            if ((call == "commit" || call == "setAutoCommit(true)") && armed.compareAndSet(true, false)) throw busy()
        }
        val runs = AtomicInteger()

        database.transaction(retry) {
            ledger.update(id eq 1L, amount plus 10L).getOrThrow()
            armed.set(runs.incrementAndGet() == 1)
        }.getOrThrow()

        assertEquals(2, runs.get())
        assertEquals(110L, ledger.balance())
    }

    @Test
    fun `a connection that cannot roll back is discarded, so nothing of the failed transaction is kept`() = real {
        val database = recorded()
        val ledger = ledger(database)
        RecordingSqlite.beforeCall = { call -> if (call == "rollback") throw SQLException("the rollback failed") }

        val outcome = database.transaction {
            ledger.insert(Entry(2, "alex", 1)).getOrThrow()
            error("the purchase failed")
        }
        RecordingSqlite.beforeCall = null

        assertInstanceOf(SculkFailure.OperationFailed::class.java, outcome)
        assertNull(ledger.findById(2).getOrThrow())
        assertEquals(100L, ledger.balance())
    }

    @Test
    fun `a batch after one that could not begin still commits all of it or none`() = real {
        val database = recorded()
        val ledger = ledger(database)
        val refused = AtomicBoolean()
        // sqlite-jdbc leaves auto-commit off when the BEGIN it sends then is refused.
        RecordingSqlite.afterCall = { call ->
            if (call == "setAutoCommit(false)" && refused.compareAndSet(false, true)) throw busy()
        }

        val first = ledger.insertAll(listOf(Entry(2, "alex", 1), Entry(3, "bob", 1)))
        val second = ledger.insertAll(listOf(Entry(2, "alex", 1), Entry(1, "taken", 1)))

        assertInstanceOf(DatabaseFailure.Conflict::class.java, first)
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, second)
        assertEquals(1L, ledger.count().getOrThrow())
    }

    @Test
    fun `a caller cancelled while the connection goes back to the pool still hears that its transaction committed`() = real {
        val database = recorded()
        val ledger = ledger(database)
        val outcome = AtomicReference<SculkResult<Int>?>()
        val armed = AtomicBoolean()
        val caller = launch(start = CoroutineStart.LAZY) {
            outcome.set(
                database.transaction { ledger.update(id eq 1L, amount plus 10L).getOrThrow().also { armed.set(true) } },
            )
        }
        // The pool clears warnings when a connection comes back, which is after the commit.
        RecordingSqlite.beforeCall = { call -> if (call == "clearWarnings" && armed.get()) caller.cancel() }

        caller.start()
        caller.join()

        assertTrue(caller.isCancelled)
        assertEquals(SculkResult.success(1), outcome.get())
        assertEquals(110L, ledger.balance())
    }

    @Test
    fun `a block that ends in an Error rolls back, and the Error reaches the caller`() = both { database ->
        val ledger = ledger(database)
        val thrown = runCatching {
            database.transaction {
                ledger.insert(Entry(2, "alex", 1)).getOrThrow()
                throw AssertionError("a broken invariant")
            }
        }.exceptionOrNull()

        assertEquals("a broken invariant", assertInstanceOf(AssertionError::class.java, thrown, database.name).message)
        assertNull(ledger.findById(2).getOrThrow())
        ledger.insert(Entry(2, "alex", 1)).getOrThrow()
    }

    @Test
    fun `an inner transaction that ended in an Error or was cancelled fails the one it joined`() = both { database ->
        val ledger = ledger(database)

        val broken = database.transaction {
            runCatching {
                database.transaction {
                    ledger.insert(Entry(2, "alex", 1)).getOrThrow()
                    throw AssertionError("half done")
                }
            }
            "carried on"
        }
        val cancelled = database.transaction {
            withTimeoutOrNull(50.milliseconds) {
                database.transaction {
                    ledger.insert(Entry(3, "bob", 1)).getOrThrow()
                    delay(10.seconds)
                }
            }
            "carried on"
        }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, broken, database.name)
        assertInstanceOf(SculkFailure.OperationFailed::class.java, cancelled, database.name)
        assertEquals(1L, ledger.count().getOrThrow())
    }

    private companion object {
        const val SQLITE_BUSY = 5
    }
}
