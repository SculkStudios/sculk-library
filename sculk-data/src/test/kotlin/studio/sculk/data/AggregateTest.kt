package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path

/** Grouped counts, sums, minimums and maximums on real SQLite and on the fake, which must agree. */
class AggregateTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }

    private val account = field<String>("account")
    private val amount = field<Long>("amount")
    private val id = field<Long>("id")
    private val streak = field<Int?>("streak")
    private val votes = field<Int>("votes")

    @AfterEach
    fun close() = scope.close()

    private fun both(block: suspend CoroutineScope.(Database) -> Unit) = runTest {
        withContext(Dispatchers.Default) {
            block(Database.open(scope, Sqlite.file(directory.resolve("data.db"))).getOrThrow())
            block(FakeDatabase())
        }
    }

    private suspend fun Database.ledger(): Repository<Entry, Long> {
        val ledger = repository<Entry, Long>("ledger").getOrThrow()
        ledger.insertAll(
            listOf(
                Entry(1, "steve", 10),
                Entry(2, "alex", 5),
                Entry(3, "steve", 7),
                Entry(4, "Steve", 1),
                Entry(5, "alex", 30),
                Entry(6, "steve", 2),
            ),
        ).getOrThrow()
        return ledger
    }

    @Test
    fun `distinct counts ignore nulls and count each stored value once per group`() = both { database ->
        val ledger = database.ledger()
        assertEquals(3L, ledger.aggregate(account.countDistinct()).getOrThrow())
        assertEquals(0L, ledger.aggregate(account.countDistinct(), id gt 100).getOrThrow())
        val tallies = database.repository<Tally, String>("tallies").getOrThrow()
        tallies.insertAll(listOf(Tally("a", 1, streak = 2), Tally("b", 4), Tally("c", 1, streak = 2), Tally("d", 1))).getOrThrow()
        val distinct = streak.countDistinct()
        val rows = tallies.aggregate(Aggregation.of(distinct).groupBy(votes).orderBy(distinct.descending())).getOrThrow()
        assertEquals(listOf(1L, 0L), rows.map { it[distinct] })
        assertThrows<IllegalArgumentException> { ledger.aggregate(distinct) }
        assertThrows<IllegalArgumentException> { ledger.aggregate(field<Long>("account").countDistinct()) }
        assertThrows<IllegalArgumentException> { ledger.select(Query.all().orderBy(distinct.ascending())) }
    }

    @Test
    fun `groups count, sum and take the largest and smallest of each group, sorted by what they computed`() = both { database ->
        val ledger = database.ledger()
        val entries = Aggregate.count()
        val total = amount.sum()
        val largest = amount.max()
        val first = id.min()

        val rows = ledger.aggregate(
            Aggregation.of(entries, total, largest, first).groupBy(account).orderBy(entries.descending(), account.ascending()),
        ).getOrThrow()

        assertEquals(listOf("steve", "alex", "Steve"), rows.map { it[account] }, database.name)
        assertEquals(listOf(3L, 2L, 1L), rows.map { it[entries] })
        assertEquals(listOf(19L, 35L, 1L), rows.map { it[total] })
        assertEquals(listOf<Long?>(10, 30, 1), rows.map { it[largest] })
        assertEquals(listOf<Long?>(1, 2, 4), rows.map { it[first] })
    }

    @Test
    fun `a condition, a limit and an offset pick the groups, ranked by a sum`() = both { database ->
        val ledger = database.ledger()
        val total = amount.sum()

        val rows = ledger.aggregate(
            Aggregation.of(total).where(id gt 1).groupBy(account).orderBy(total.descending()).limit(1).offset(1),
        ).getOrThrow()

        assertEquals(listOf("steve"), rows.map { it[account] }, database.name)
        assertEquals(listOf(9L), rows.map { it[total] })
    }

    @Test
    fun `without groups there is one result, zero and null over no rows`() = both { database ->
        val ledger = database.ledger()

        assertEquals(6L, ledger.aggregate(Aggregate.count()).getOrThrow(), database.name)
        assertEquals(55L, ledger.aggregate(amount.sum()).getOrThrow())
        assertEquals("steve", ledger.aggregate(account.max()).getOrThrow())
        assertEquals("Steve", ledger.aggregate(account.min()).getOrThrow())
        assertEquals(0L, ledger.aggregate(Aggregate.count(), account eq "nobody").getOrThrow())
        assertEquals(0L, ledger.aggregate(amount.sum(), account eq "nobody").getOrThrow())
        assertNull(ledger.aggregate(amount.max(), account eq "nobody").getOrThrow())
    }

    @Test
    fun `rows with a null grouped property form one group, sorted first, and a sum of only nulls is zero`() = both { database ->
        val tallies = database.repository<Tally, String>("tallies").getOrThrow()
        tallies.insertAll(listOf(Tally("a", 1, streak = 2), Tally("b", 4), Tally("c", 2, streak = 2), Tally("d", 8))).getOrThrow()
        val players = Aggregate.count()
        val total = votes.sum()
        val streaks = streak.sum()

        val rows = tallies.aggregate(Aggregation.of(players, total, streaks).groupBy(streak).orderBy(streak.ascending())).getOrThrow()

        assertEquals(listOf(null, 2), rows.map { it[streak] }, database.name)
        assertEquals(listOf(2L, 2L), rows.map { it[players] })
        assertEquals(listOf(12L, 3L), rows.map { it[total] })
        assertEquals(listOf(0L, 4L), rows.map { it[streaks] })
    }

    @Test
    fun `sorting by what it neither groups by nor computes, or reading what it does not have, is refused`() = both { database ->
        val ledger = database.ledger()
        val entries = Aggregate.count()

        assertThrows<IllegalArgumentException> { ledger.aggregate(Aggregation.of(entries).groupBy(account).orderBy(amount.ascending())) }
        assertThrows<IllegalArgumentException> { ledger.aggregate(Aggregation.of(entries).orderBy(amount.max().descending())) }
        assertThrows<IllegalArgumentException> { ledger.select(Query.all().orderBy(entries.descending())) }
        val row = ledger.aggregate(Aggregation.of(entries)).getOrThrow().single()
        assertThrows<IllegalArgumentException> { row[account] }
        assertThrows<IllegalArgumentException> { row[amount.sum()] }
    }

    @Test
    fun `an aggregation computes each value once and groups by each property once`() {
        val entries = Aggregate.count()
        assertThrows<IllegalArgumentException> { Aggregation.of() }
        assertThrows<IllegalArgumentException> { Aggregation.of(entries, entries) }
        assertThrows<IllegalArgumentException> { Aggregation.of(entries).groupBy(account, account) }
        assertThrows<IllegalArgumentException> { field<Boolean>("online").max() }
    }
}
