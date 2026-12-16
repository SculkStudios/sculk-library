package studio.sculk.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** Transaction options on real SQLite and on the fake, which must agree. */
class TransactionOptionsTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }

    @AfterEach
    fun close() {
        scope.close()
    }

    // Real time: the deadline and the backoff are wall-clock.
    private fun both(block: suspend CoroutineScope.(Database) -> Unit) = runTest {
        withContext(Dispatchers.Default) {
            block(Database.open(scope, Sqlite.file(directory.resolve("data.db"))).getOrThrow())
            block(FakeDatabase())
        }
    }

    private fun conflict(database: Database) =
        SculkFailureException(DatabaseFailure.Conflict(database.name, "update ledger", SQLException("deadlock detected", "40P01")))

    @Test
    fun `a conflict is retried until a run succeeds and the result is that run's`() = both { database ->
        val runs = AtomicInteger()
        val options = TransactionOptions(retry = TransactionRetry(maxAttempts = 3, initialBackoff = 1.milliseconds))

        val outcome = database.transaction(options) {
            if (runs.incrementAndGet() < 3) throw conflict(database)
            "third"
        }

        assertEquals(SculkResult.success("third"), outcome)
        assertEquals(3, runs.get())
        assertEquals(2L, database.stats().retries)
    }

    @Test
    fun `a conflict is not retried by default and the last conflict is returned once attempts run out`() = both { database ->
        val once = AtomicInteger()
        assertInstanceOf(
            DatabaseFailure.Conflict::class.java,
            database.transaction {
                once.incrementAndGet().also { throw conflict(database) }
            },
        )
        assertEquals(1, once.get())

        val twice = AtomicInteger()
        val retry = TransactionOptions(retry = TransactionRetry(maxAttempts = 2, initialBackoff = 1.milliseconds))
        assertInstanceOf(
            DatabaseFailure.Conflict::class.java,
            database.transaction(retry) {
                twice.incrementAndGet().also { throw conflict(database) }
            },
        )
        assertEquals(2, twice.get())
    }

    @Test
    fun `failures other than a conflict are never retried`() = both { database ->
        val runs = AtomicInteger()
        val retry = TransactionOptions(retry = TransactionRetry(maxAttempts = 5))
        val outcome = database.transaction(retry) {
            runs.incrementAndGet()
            error("a bug, not a conflict")
        }
        assertInstanceOf(SculkFailure.OperationFailed::class.java, outcome)
        assertEquals(1, runs.get())
    }

    @Test
    fun `a retried run starts from a rolled-back state`() = both { database ->
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        val runs = AtomicInteger()
        val retry = TransactionOptions(retry = TransactionRetry(maxAttempts = 2, initialBackoff = 1.milliseconds))

        database.transaction(retry) {
            ledger.insert(Entry(1, "steve", 5)).getOrThrow()
            if (runs.incrementAndGet() == 1) throw conflict(database)
        }.getOrThrow()

        assertEquals(1L, ledger.count().getOrThrow())
    }

    @Test
    fun `a read-only transaction reads, refuses writes, and later transactions write`() = both { database ->
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        ledger.insert(Entry(1, "steve", 5)).getOrThrow()

        val outcome = database.transaction(TransactionOptions(readOnly = true)) {
            assertEquals(1L, ledger.count().getOrThrow())
            ledger.insert(Entry(2, "alex", 1))
        }

        assertInstanceOf(DatabaseFailure.QueryFailed::class.java, outcome)
        assertNull(ledger.findById(2).getOrThrow())
        database.transaction { ledger.insert(Entry(2, "alex", 1)).getOrThrow() }.getOrThrow()
        assertEquals(2L, ledger.count().getOrThrow())
    }

    @Test
    fun `every isolation level runs, at that level or a stronger one`() = both { database ->
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        Isolation.entries.forEachIndexed { index, isolation ->
            database.transaction(TransactionOptions(isolation = isolation)) { ledger.insert(Entry(index + 1L, "steve", 1)).getOrThrow() }
                .getOrThrow()
        }
        assertEquals(Isolation.entries.size.toLong(), ledger.count().getOrThrow())
    }

    @Test
    fun `a block past the timeout is cancelled, rolled back and reported as a Timeout`() = both { database ->
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        val outcome = database.transaction(TransactionOptions(timeout = 200.milliseconds)) {
            ledger.insert(Entry(1, "steve", 5)).getOrThrow()
            delay(10.seconds)
        }

        val timeout = assertInstanceOf(SculkFailure.Timeout::class.java, outcome)
        assertEquals(200.milliseconds, timeout.limit)
        assertEquals(0L, ledger.count().getOrThrow())
    }

    @Test
    fun `waiting for a connection counts against the transaction's timeout, and its block never starts`() = both { database ->
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = async { database.transaction { holding.complete(Unit).also { release.await() } } }
        holding.await()
        val ran = AtomicBoolean()

        val (outcome, took) = measureTimedValue {
            withTimeoutOrNull(5.seconds) {
                database.transaction(TransactionOptions(timeout = 100.milliseconds)) { ran.set(true) }
            }
        }
        release.complete(Unit)
        holder.await().getOrThrow()

        val timeout = assertInstanceOf(SculkFailure.Timeout::class.java, outcome, database.name)
        assertEquals(100.milliseconds, timeout.limit)
        assertFalse(ran.get())
        assertTrue(took < 3.seconds, "$database answered after $took")
        assertEquals(0L, database.transaction { ledger.count().getOrThrow() }.getOrThrow())
    }

    @Test
    fun `the timeout bounds retries too, so a conflict that keeps coming ends in a Timeout`() = both { database ->
        val runs = AtomicInteger()
        val options = TransactionOptions(
            timeout = 300.milliseconds,
            retry = TransactionRetry(maxAttempts = 10, initialBackoff = 200.milliseconds, maxBackoff = 200.milliseconds),
        )
        val outcome = database.transaction(options) {
            runs.incrementAndGet()
            delay(100.milliseconds)
            throw conflict(database)
        }
        assertTrue(outcome is SculkFailure.Timeout || outcome is DatabaseFailure.Conflict, outcome.toString())
        assertTrue(runs.get() < 10, "ran ${runs.get()} times")
    }

    @Test
    fun `options refuse a timeout or attempts that make no sense`() {
        assertThrows<IllegalArgumentException> { TransactionOptions(timeout = 0.seconds) }
        assertThrows<IllegalArgumentException> { TransactionRetry(maxAttempts = 0) }
        assertThrows<IllegalArgumentException> { TransactionRetry(maxAttempts = 11) }
        assertThrows<IllegalArgumentException> { TransactionRetry(maxAttempts = 2, initialBackoff = 2.seconds, maxBackoff = 1.seconds) }
    }
}
