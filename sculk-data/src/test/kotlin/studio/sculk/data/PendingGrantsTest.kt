package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.time.SculkClock
import java.nio.file.Path
import java.sql.SQLException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/** Coins as text, failing for anything that is not a whole number, as a removed reward would. */
object CoinsCodec : GrantCodec<Long> {
    override fun encode(value: Long): String = value.toString()

    override fun decode(payload: String): SculkResult<Long> =
        payload.toLongOrNull()?.let { SculkResult.success(it) } ?: SculkFailure.InvalidInput("coins", "a whole number", payload)
}

/** [PendingGrants] on real SQLite, two pools on one file standing in for two servers, and on the fake. */
class PendingGrantsTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }

    @AfterEach
    fun close() = scope.close()

    // Real time: SQLite's busy timeout and the pool's waits are wall-clock.
    private fun both(block: suspend CoroutineScope.(Database) -> Unit) = runTest {
        withContext(Dispatchers.Default) {
            block(Database.open(scope, Sqlite.file(directory.resolve("grants.db"))).getOrThrow())
            block(FakeDatabase())
        }
    }

    /** Two servers' queues over one SQLite file. */
    private suspend fun servers(): Pair<PendingGrants<Long>, PendingGrants<Long>> {
        val settings = Sqlite.file(directory.resolve("shared.db"))
        val first = Database.open(scope, settings.with { name = "first" }).getOrThrow()
        val second = Database.open(scope, settings.with { name = "second" }).getOrThrow()
        return first.pendingGrants("grants", CoinsCodec).getOrThrow() to second.pendingGrants("grants", CoinsCodec).getOrThrow()
    }

    @Test
    fun `an owner's grants come back oldest first and a row that does not decode is kept apart, unpaid`() = both { database ->
        val clock = TickingClock()
        val grants = database.pendingGrants("grants", CoinsCodec, clock).getOrThrow()
        val rows = database.repository<GrantRow, String>("grants").getOrThrow()
        grants.enqueue("steve", "vote:a", 5).getOrThrow()
        grants.enqueue("alex", "vote:a", 7).getOrThrow()
        rows.insert(GrantRow("broken", "steve", "vote:b", "a removed reward", clock.now().toEpochMilli())).getOrThrow()
        grants.enqueue("steve", "vote:c", 9).getOrThrow()

        val batch = grants.pending("steve").getOrThrow()

        assertEquals(listOf(5L, 9L), batch.grants.map { it.value }, database.name)
        assertEquals(listOf("vote:a", "vote:c"), batch.grants.map { it.reason })
        assertEquals(listOf("broken"), batch.undecodable.map { it.row.id })
        assertEquals(3L, grants.count("steve").getOrThrow())
        val audit = grants.audit().getOrThrow()
        assertEquals(4L, audit.rows)
        assertEquals(listOf("broken"), audit.undecodable.map { it.row.id })
    }

    @Test
    fun `a delivery that fails puts the grant back under its id and a later redemption pays it once`() = both { database ->
        val grants = database.pendingGrants("grants", CoinsCodec).getOrThrow()
        val grant = grants.enqueue("steve", "vote:a", 5).getOrThrow()
        val paid = AtomicInteger()

        val failed = grants.redeem<Int>(grant) { SculkFailure.Closed("player steve's inventory") }
        val thrown = grants.redeem<Int>(grant) { error("a bug in the delivery") }
        val queued = grants.pending("steve").getOrThrow().grants.single()
        val delivered = grants.redeem(queued) { coins -> SculkResult.success(paid.addAndGet(coins.toInt())) }
        val again = grants.redeem(queued) { coins -> SculkResult.success(paid.addAndGet(coins.toInt())) }

        assertInstanceOf(SculkFailure.Closed::class.java, failed, database.name)
        assertInstanceOf(SculkFailure.OperationFailed::class.java, thrown)
        assertEquals(grant.id, queued.id)
        assertEquals(5, assertInstanceOf(Redemption.Delivered::class.java, delivered.getOrThrow()).value)
        assertSame(Redemption.Taken, again.getOrThrow())
        assertEquals(5, paid.get())
        assertEquals(0L, grants.count("steve").getOrThrow())
    }

    @Test
    fun `a delivery whose outcome is unknown is never queued again, and its row comes back with the failure`() = both { database ->
        val grants = database.pendingGrants("grants", CoinsCodec).getOrThrow()
        val timeout = SculkFailure.Timeout("The economy provider's answer", 30.seconds)
        val crashed = SculkFailure.OperationFailed("deposit 5 to steve", IllegalStateException("the provider could not save"))
        val lost = DatabaseFailure.QueryFailed("other", "update wallets", SQLException("the connection was lost", "08S01"))
        val unknown: List<Pair<SculkFailure, suspend (Long) -> SculkResult<Int>>> = listOf(
            timeout to { timeout },
            timeout to { throw SculkFailureException(timeout) },
            crashed to { crashed },
            lost to { lost },
        )

        unknown.forEach { (failure, deliver) ->
            val grant = grants.enqueue("steve", "vote:a", 5).getOrThrow()

            val outcome = assertInstanceOf(GrantNotRequeued::class.java, grants.redeem(grant, deliver), database.name)

            assertSame(failure, outcome.delivery)
            assertEquals(GrantRow(grant.id, "steve", "vote:a", "5", grant.createdAt.toEpochMilli()), outcome.row)
            assertTrue("unknown" in outcome.message, outcome.message)
            assertFalse("was not paid" in outcome.describe(), outcome.describe())
            assertEquals(0L, grants.count("steve").getOrThrow())
        }
    }

    @Test
    fun `requeueing one grant twice queues it once`() = both { database ->
        val grants = database.pendingGrants("grants", CoinsCodec).getOrThrow()
        val grant = grants.enqueue("steve", "vote:a", 5).getOrThrow()
        assertTrue(grants.take(grant.id).getOrThrow())

        assertTrue(grants.requeue(grant).getOrThrow(), database.name)
        assertFalse(grants.requeue(grant).getOrThrow())
        assertEquals(1L, grants.count("steve").getOrThrow())
        assertFalse(grants.take("never-queued").getOrThrow())
    }

    @Test
    fun `a grant queued in a transaction that rolls back is never queued`() = both { database ->
        val grants = database.pendingGrants("grants", CoinsCodec).getOrThrow()

        database.transaction {
            grants.enqueue("steve", "vote:a", 5).getOrThrow()
            error("the vote failed to record")
        }

        assertEquals(0L, grants.count("steve").getOrThrow(), database.name)
    }

    @Test
    fun `a redemption whose delivery writes in the same transaction commits both or neither`() = both { database ->
        val grants = database.pendingGrants("grants", CoinsCodec).getOrThrow()
        val wallets = database.repository<Entry, Long>("wallets").getOrThrow()
        wallets.insert(Entry(1, "steve", 0)).getOrThrow()
        val balance = field<Long>("amount")
        val grant = grants.enqueue("steve", "vote:a", 5).getOrThrow()
        val credit: suspend (Long) -> SculkResult<Int> = { coins -> wallets.update(field<Long>("id") eq 1L, balance plus coins) }

        // A crash after the delivery and before the commit: both the take and the credit roll back.
        database.transaction {
            grants.redeem(grant, credit).getOrThrow()
            error("the server stopped before the commit")
        }
        val kept = grants.count("steve").getOrThrow()
        val unpaid = wallets.findById(1).getOrThrow()?.amount
        database.transaction { grants.redeem(grant, credit).getOrThrow() }.getOrThrow()

        assertEquals(1L, kept, database.name)
        assertEquals(0L, unpaid)
        assertEquals(5L, wallets.findById(1).getOrThrow()?.amount)
        assertEquals(0L, grants.count("steve").getOrThrow())
    }

    @Test
    fun `of a hundred racing takes of one grant from two servers, exactly one wins`() = runTest {
        withContext(Dispatchers.Default) {
            val (first, second) = servers()
            val grant = first.enqueue("steve", "vote:a", 5).getOrThrow()

            val won = (1..100).map { attempt ->
                val queue = if (attempt % 2 == 0) first else second
                async { queue.take(grant.id).getOrThrow() }
            }.awaitAll()

            assertEquals(1, won.count { it })
        }
    }

    @Test
    fun `of thirty racing redemptions of each of ten grants from two servers, each is delivered exactly once`() = runTest {
        withContext(Dispatchers.Default) {
            val (first, second) = servers()
            val queued = (1..10).map { first.enqueue("steve", "vote:$it", it.toLong()).getOrThrow() }
            val deliveries = AtomicInteger()
            val paid = AtomicInteger()

            val outcomes = queued.flatMap { grant ->
                (1..30).map { attempt ->
                    val queue = if (attempt % 2 == 0) first else second
                    async {
                        queue.redeem(grant) { coins ->
                            deliveries.incrementAndGet()
                            SculkResult.success(paid.addAndGet(coins.toInt()))
                        }.getOrThrow()
                    }
                }
            }.awaitAll()

            assertEquals(10, outcomes.count { it is Redemption.Delivered })
            assertEquals(10, deliveries.get())
            assertEquals(55, paid.get())
            assertEquals(0L, second.count("steve").getOrThrow())
        }
    }

    @Test
    fun `a codec over a string format reads back what it wrote and refuses what it cannot read`() {
        val codec = GrantCodec.of(Json, serializer<List<String>>())

        assertEquals(listOf("diamond", "emerald"), codec.decode(codec.encode(listOf("diamond", "emerald"))).getOrThrow())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, codec.decode("<broken>"))
    }

    private class TickingClock : SculkClock {
        private var millis = 1_000L

        override fun now(): Instant = Instant.ofEpochMilli(millis++)

        override fun monotonicNanos(): Long = millis * 1_000_000
    }
}
