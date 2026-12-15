package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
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

@Serializable
data class Purchase(@Id val id: String, val item: String = "sword")

/** A call inside a transaction that Sculk refuses before any statement runs, on real SQLite and on the fake. */
class RefusedCallTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val id = field<Long>("id")
    private val amount = field<Long>("amount")

    @AfterEach
    fun close() = scope.close()

    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private fun both(block: suspend CoroutineScope.(Database) -> Unit) = real {
        block(Database.open(scope, Sqlite.file(directory.resolve("data.db"))).getOrThrow())
        block(FakeDatabase())
    }

    private suspend fun ledger(database: Database): Repository<Entry, Long> =
        database.repository<Entry, Long>("ledger").getOrThrow().also { it.insert(Entry(1, "steve", 100)).getOrThrow() }

    private suspend fun Repository<Entry, Long>.balance(): Long? = findById(1).getOrThrow()?.amount

    @Test
    fun `a write refused before it reaches the engine fails its transaction even when the block carries on`() = both { database ->
        val ledger = ledger(database)
        val purchases = database.repository<Purchase, String>("purchases").getOrThrow()
        val overlong = "x".repeat(EntitySchema.MAX_TEXT_KEY + 1)

        val refusals: List<suspend () -> SculkResult<*>> = listOf(
            { purchases.insert(Purchase(overlong)) },
            { purchases.insertAll(listOf(Purchase("a"), Purchase(overlong))) },
            { purchases.upsert(Purchase(overlong)) },
            { purchases.insertIfAbsent(Purchase(overlong)) },
            { purchases.deleteById(overlong) },
            { purchases.findById(overlong) },
        )
        refusals.forEach { refused ->
            val outcome = database.transaction {
                ledger.update(id eq 1L, amount minus 60L).getOrThrow()
                refused()
                "carried on"
            }
            assertInstanceOf(SculkFailure.InvalidInput::class.java, outcome, database.name)
        }

        assertEquals(100L, ledger.balance())
        assertEquals(0L, purchases.count().getOrThrow())
    }

    @Test
    fun `a repository refused inside a transaction fails it even when the block carries on`() = both { database ->
        val ledger = ledger(database)
        val strict = RepositoryOptions(indexes = tableIndexes { index("account") }, schema = SchemaMode.STRICT)

        val outcome = database.transaction {
            ledger.update(id eq 1L, amount minus 60L).getOrThrow()
            database.repository<Entry, Long>("ledger", strict)
            "carried on"
        }

        assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, outcome, database.name)
        assertEquals(100L, ledger.balance())
    }

    @Test
    fun `on an engine that commits schema changes the fake refuses to open a new table inside a transaction`() = real {
        listOf(DatabaseEngine.MYSQL, DatabaseEngine.MARIADB).forEach { engine ->
            val database = FakeDatabase(engine = engine)
            val ledger = ledger(database)

            val outcome = database.transaction {
                ledger.update(id eq 1L, amount minus 60L).getOrThrow()
                database.repository<Entry, Long>("ledger").getOrThrow()
                database.repository<Purchase, String>("purchases")
                "carried on"
            }

            assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, outcome, "$engine")
            assertEquals(100L, ledger.balance())
            assertNull(database.inspect("purchases").getOrThrow())
        }
        val lite = FakeDatabase(engine = DatabaseEngine.SQLITE)
        lite.transaction { lite.repository<Purchase, String>("purchases").getOrThrow() }.getOrThrow()
    }
}
