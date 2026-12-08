package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path

/** Keyset paging on real SQLite and on the fake, which must agree. */
class PagingTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }

    @AfterEach
    fun close() {
        scope.close()
    }

    private fun both(block: suspend CoroutineScope.(Database) -> Unit) = runTest {
        withContext(Dispatchers.Default) {
            block(Database.open(scope, Sqlite.file(directory.resolve("data.db"))).getOrThrow())
            block(FakeDatabase())
        }
    }

    private suspend fun Database.ledger(rows: Int): Repository<Entry, Long> =
        repository<Entry, Long>("ledger").getOrThrow().also { ledger ->
            ledger.insertAll((1L..rows).map { Entry(it, if (it % 2 == 0L) "steve" else "alex", it) }).getOrThrow()
        }

    @Test
    fun `every matching row is handed over once, in key order, in pages of at most the page size`() = both { database ->
        val ledger = database.ledger(25)
        val pages = mutableListOf<List<Long>>()

        val handed = ledger.forEachPage(field(Entry::account) eq "steve", pageSize = 5) { page -> pages += page.map { it.id } }

        assertEquals(SculkResult.success(12L), handed)
        assertEquals((2L..24L step 2).toList(), pages.flatten())
        assertEquals(listOf(5, 5, 2), pages.map { it.size })
    }

    @Test
    fun `a table that fills the last page exactly ends with no empty page handed over`() = both { database ->
        val ledger = database.ledger(10)
        val sizes = mutableListOf<Int>()

        assertEquals(SculkResult.success(10L), ledger.forEachPage(pageSize = 5) { sizes += it.size })
        assertEquals(listOf(5, 5), sizes)
        assertEquals(SculkResult.success(0L), ledger.forEachPage(field(Entry::account) eq "nobody") { error("no page expected") })
    }

    @Test
    fun `the action may write to the table between pages without rows being skipped or repeated`() = both { database ->
        val ledger = database.ledger(20)
        val seen = mutableListOf<Long>()

        ledger.forEachPage(pageSize = 3) { page ->
            seen += page.map { it.id }
            page.forEach { ledger.update(field(Entry::id) eq it.id, field(Entry::amount) setTo 0).getOrThrow() }
        }.getOrThrow()

        assertEquals((1L..20L).toList(), seen)
        assertEquals(20L, ledger.count(field(Entry::amount) eq 0).getOrThrow())
    }

    @Test
    fun `a page size outside one to ten thousand is refused`() = both { database ->
        val ledger = database.ledger(1)
        assertThrows<IllegalArgumentException> { ledger.forEachPage(pageSize = 0) {} }
        assertThrows<IllegalArgumentException> { ledger.forEachPage(pageSize = 10_001) {} }
    }

    @Test
    fun `a page that fails ends the walk with that failure`() = both { database ->
        val ledger = database.ledger(10)
        var pages = 0

        val outcome = ledger.forEachPage(pageSize = 4) {
            if (++pages == 1) database.close()
        }

        assertInstanceOf(SculkFailure.Closed::class.java, outcome)
        assertEquals(1, pages)
    }
}
