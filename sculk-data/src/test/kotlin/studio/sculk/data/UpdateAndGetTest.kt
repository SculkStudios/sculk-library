package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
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

@Serializable
data class Tally(@Id val player: String, val votes: Int, val streak: Int? = null, val best: Long = 0)

/**
 * SQLite with an update that returns nothing, so [Repository.updateAndGet] takes the locked read-back
 * MySQL and MariaDB take, on a real engine.
 */
object LockingSqlite : DatabaseDriver by Sqlite {
    override val dialect: Dialect = object : Dialect by Sqlite.dialect {
        override fun updateReturning(columns: List<String>): String? = null
    }

    fun file(path: Path): DatabaseSettings = Sqlite.file(path).with { driver = LockingSqlite }
}

class UpdateAndGetTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val warnings = mutableListOf<String>()

    private val player = field<String>("player")
    private val votes = field<Int>("votes")
    private val streak = field<Int?>("streak")
    private val best = field<Long>("best")

    @AfterEach
    fun close() = scope.close()

    // Real time: SQLite's busy timeout and the pool's waits are wall-clock.
    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun open(settings: DatabaseSettings): Database =
        Database.open(scope, settings) { warnings += it.describe() }.getOrThrow()

    private suspend fun Database.tallies(): Repository<Tally, String> = repository<Tally, String>("tallies").getOrThrow()

    private fun returning() = Sqlite.file(directory.resolve("returning.db"))

    private fun locking() = LockingSqlite.file(directory.resolve("locking.db"))

    @Test
    fun `an increment returns the row as the update left it`() = real {
        for (settings in listOf(returning(), locking())) {
            val tallies = open(settings).tallies()
            tallies.insert(Tally("steve", 4, streak = null, best = 9)).getOrThrow()

            val changed = tallies.updateAndGet(player eq "steve", votes plus 1, streak plus 1).getOrThrow()

            assertEquals(listOf(Tally("steve", 5, streak = 1, best = 9)), changed, settings.url)
            assertEquals(Tally("steve", 5, streak = 1, best = 9), tallies.findById("steve").getOrThrow())
        }
    }

    @Test
    fun `a hundred concurrent increments each get their own count and none is lost`() = real {
        for (settings in listOf(returning(), locking())) {
            val tallies = open(settings).tallies()
            tallies.insert(Tally("steve", 0)).getOrThrow()

            val counts = (1..100).map {
                async { tallies.updateAndGet(player eq "steve", votes plus 1).getOrThrow().single().votes }
            }.awaitAll()

            assertEquals((1..100).toList(), counts.sorted(), settings.url)
            assertEquals(100, tallies.findById("steve").getOrThrow()?.votes)
        }
    }

    @Test
    fun `increments from two pools on one file each get their own count and none is lost`() = real {
        for (path in listOf("returning-shared.db", "locking-shared.db")) {
            val settings = directory.resolve(path).let { if (path.startsWith("locking")) LockingSqlite.file(it) else Sqlite.file(it) }
            val first = open(settings.with { name = "first" }).tallies()
            val second = open(settings.with { name = "second" }).tallies()
            first.insert(Tally("steve", 0)).getOrThrow()

            val counts = (1..100).map { attempt ->
                val tallies = if (attempt % 2 == 0) first else second
                async { tallies.updateAndGet(player eq "steve", votes plus 1).getOrThrow().single().votes }
            }.awaitAll()

            assertEquals((1..100).toList(), counts.sorted(), path)
            assertEquals(100, second.findById("steve").getOrThrow()?.votes)
        }
    }

    @Test
    fun `a missing row changes nothing and returns no rows`() = real {
        for (settings in listOf(returning(), locking())) {
            val tallies = open(settings).tallies()

            assertEquals(emptyList<Tally>(), tallies.updateAndGet(player eq "alex", votes plus 1).getOrThrow())
            assertEquals(0L, tallies.count().getOrThrow())
        }
    }

    @Test
    fun `a guard that no longer holds returns no rows and leaves the row as it was`() = real {
        for (settings in listOf(returning(), locking())) {
            val tallies = open(settings).tallies()
            tallies.insert(Tally("steve", 100)).getOrThrow()
            val spend = (player eq "steve") and (votes ge 60)

            val spent = (1..10).map { async { tallies.updateAndGet(spend, votes minus 60).getOrThrow() } }.awaitAll()

            assertEquals(listOf(listOf(Tally("steve", 40))), spent.filter { it.isNotEmpty() }, settings.url)
            assertEquals(40, tallies.findById("steve").getOrThrow()?.votes)
        }
    }

    @Test
    fun `inside a transaction that rolls back the returned change is undone`() = real {
        for (settings in listOf(returning(), locking())) {
            val database = open(settings)
            val tallies = database.tallies()
            tallies.insert(Tally("steve", 1)).getOrThrow()

            val failed = database.transaction {
                val seen = tallies.updateAndGet(player eq "steve", votes plus 1).getOrThrow().single().votes
                assertEquals(2, seen)
                throw IllegalStateException("abort")
            }

            assertInstanceOf(SculkFailure::class.java, failed)
            assertEquals(1, tallies.findById("steve").getOrThrow()?.votes, settings.url)
        }
    }

    @Test
    fun `many rows are changed and returned across key batches on the locked path`() = real {
        val tallies = open(locking()).tallies()
        tallies.insertAll((1..1200).map { Tally("p$it", it) }).getOrThrow()

        val changed = tallies.updateAndGet(votes gt 100, best setTo 7L).getOrThrow()

        assertEquals((101..1200).map { Tally("p$it", it, best = 7) }, changed.sortedBy { it.votes })
        assertEquals(1100L, tallies.count(best eq 7L).getOrThrow())
    }

    @Test
    fun `the fake returns what SQLite returns, row for row`() = real {
        val rows = listOf(Tally("alex", 3, streak = null), Tally("steve", 7, streak = 2, best = 5), Tally("notch", 12, streak = 4))
        val engines = listOf(open(returning()).tallies(), open(locking()).tallies(), FakeDatabase().tallies())
        engines.forEach { it.insertAll(rows).getOrThrow() }
        val changes = listOf(
            (votes ge 5) to arrayOf(votes plus 1, streak plus 1),
            (player eq "alex") to arrayOf(caseWhen(streak.isNull(), streak setTo 1, streak plus 1), best setTo 3L),
            (player eq "nobody") to arrayOf(votes plus 1),
            ((votes lt 10) or (streak ge 5)) to arrayOf(votes minus 2, best plus 1L),
        )

        for ((where, assignments) in changes) {
            val results = engines.map { tallies -> tallies.updateAndGet(where, *assignments).getOrThrow().sortedBy { it.player } }
            assertEquals(results.last(), results[0], where.toString())
            assertEquals(results.last(), results[1], where.toString())
        }
        val tables = engines.map { it.findAll().getOrThrow().sortedBy { tally -> tally.player } }
        assertTrue(tables.all { it == tables.last() }, tables.toString())
    }

    @Test
    fun `an update the repository refuses throws before anything runs`() = real {
        for (repository in listOf(open(returning()).tallies(), open(locking()).tallies(), FakeDatabase().tallies())) {
            assertThrows<IllegalArgumentException> { repository.updateAndGet(player eq "steve", player setTo "alex") }
            assertThrows<IllegalArgumentException> { repository.updateAndGet(player eq "steve") }
            assertThrows<IllegalArgumentException> { repository.updateAndGet(field<Int>("missing") eq 1, votes plus 1) }
        }
    }
}
