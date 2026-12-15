package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path

/** [Database.tableExists], [Database.rowCount] and [Database.renameTables] on real SQLite and on the fake. */
class TableAdminTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }

    @AfterEach
    fun close() = scope.close()

    private fun both(block: suspend CoroutineScope.(Database) -> Unit) = runTest {
        withContext(Dispatchers.Default) {
            block(Database.open(scope, Sqlite.file(directory.resolve("data.db"))).getOrThrow())
            block(FakeDatabase())
        }
    }

    private suspend fun Database.ledger(table: String, vararg entries: Entry): Repository<Entry, Long> {
        val ledger = repository<Entry, Long>(table) { unique("account") }.getOrThrow()
        ledger.insertAll(entries.toList()).getOrThrow()
        return ledger
    }

    @Test
    fun `a table exists once a repository made it, and its rows are counted by name`() = both { database ->
        assertFalse(database.tableExists("ledger").getOrThrow(), database.name)
        database.ledger("ledger", Entry(1, "steve", 5), Entry(2, "alex", 3))

        assertTrue(database.tableExists("ledger").getOrThrow())
        assertTrue(database.tableExists("LEDGER").getOrThrow())
        assertEquals(2L, database.rowCount("ledger").getOrThrow())
        assertInstanceOf(DatabaseFailure.QueryFailed::class.java, database.rowCount("missing"))
        assertThrows<IllegalArgumentException> { database.rowCount("ledger; DROP TABLE ledger") }
    }

    @Test
    fun `a renamed table keeps its rows and indexes, and a new table can take the old name with its own index`() = both { database ->
        database.ledger("ledger", Entry(1, "steve", 5))

        database.renameTables("ledger" to "ledger_old").getOrThrow()
        val fresh = database.ledger("ledger", Entry(9, "steve", 1))
        val old = database.repository<Entry, Long>("ledger_old") { unique("account") }.getOrThrow()

        assertEquals(listOf(Entry(1, "steve", 5)), old.findAll().getOrThrow(), database.name)
        assertEquals(listOf(Entry(9, "steve", 1)), fresh.findAll().getOrThrow())
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, old.insert(Entry(2, "steve", 1)))
        val indexes = database.inspect("ledger_old").getOrThrow()?.indexes.orEmpty().map { it.name }
        assertTrue("ledger_old_account_key" in indexes, indexes.toString())
    }

    @Test
    fun `a chain of renames swaps two tables in one step`() = both { database ->
        database.ledger("current", Entry(1, "current", 1))
        database.ledger("next", Entry(2, "next", 2))

        database.renameTables("current" to "spare", "next" to "current", "spare" to "next").getOrThrow()

        val current = database.repository<Entry, Long>("current").getOrThrow()
        val next = database.repository<Entry, Long>("next").getOrThrow()
        assertEquals(listOf(Entry(2, "next", 2)), current.findAll().getOrThrow(), database.name)
        assertEquals(listOf(Entry(1, "current", 1)), next.findAll().getOrThrow())
        assertFalse(database.tableExists("spare").getOrThrow())
    }

    @Test
    fun `a rename that cannot run renames nothing`() = both { database ->
        database.ledger("first", Entry(1, "steve", 1))
        database.ledger("second", Entry(2, "alex", 2))

        val taken = database.renameTables("first" to "moved", "second" to "moved")
        val missing = database.renameTables("first" to "moved", "nothing" to "else")

        assertInstanceOf(SculkFailure.InvalidInput::class.java, taken, database.name)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, missing)
        assertTrue(database.tableExists("first").getOrThrow())
        assertTrue(database.tableExists("second").getOrThrow())
        assertFalse(database.tableExists("moved").getOrThrow())
        assertThrows<IllegalArgumentException> { database.renameTables() }
        assertThrows<IllegalArgumentException> { database.renameTables("first" to "FIRST") }
    }

    @Test
    fun `a repository opened before a rename fails instead of writing to the moved table`() = both { database ->
        val ledger = database.ledger("ledger", Entry(1, "steve", 1))

        database.renameTables("ledger" to "archive").getOrThrow()

        assertInstanceOf(DatabaseFailure::class.java, ledger.insert(Entry(2, "alex", 2)), database.name)
        assertEquals(1L, database.rowCount("archive").getOrThrow())
    }

    @Test
    fun `the fake refuses a rename inside a transaction, which it cannot roll back`() = runTest {
        val database = FakeDatabase()
        database.ledger("ledger")

        val outcome = database.transaction { database.renameTables("ledger" to "archive") }

        assertInstanceOf(IllegalStateException::class.java, assertInstanceOf(SculkFailure.OperationFailed::class.java, outcome).cause)
        assertTrue(database.tableExists("ledger").getOrThrow())
    }
}
