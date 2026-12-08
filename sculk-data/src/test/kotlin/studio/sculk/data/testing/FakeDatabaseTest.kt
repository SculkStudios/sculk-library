package studio.sculk.data.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.data.Account
import studio.sculk.data.Coins
import studio.sculk.data.DatabaseFailure
import studio.sculk.data.Entry
import studio.sculk.data.Rank
import studio.sculk.data.findBy
import studio.sculk.data.repository
import studio.sculk.getOrThrow

class FakeDatabaseTest {
    private val database = FakeDatabase()
    private val steve = Account("steve", Coins(10), Rank.MEMBER, active = true, level = 3)
    private val alex = Account("alex", Coins(20), Rank.MODERATOR, active = false, level = 9, nickname = "Al")

    @Test
    fun `rows read back as the entities written`() = runTest {
        val accounts = database.repository<Account, String>("accounts").getOrThrow()

        accounts.insertAll(listOf(steve, alex)).getOrThrow()

        assertEquals(steve, accounts.findById("steve").getOrThrow())
        assertNull(accounts.findById("nobody").getOrThrow())
        assertEquals(setOf(steve, alex), accounts.findAll().getOrThrow().toSet())
        assertEquals(listOf(alex), accounts.findBy("rank", Rank.MODERATOR).getOrThrow())
        assertEquals(listOf(steve), accounts.findBy<Account, String, String?>("nickname", null).getOrThrow())
        assertEquals(2L, accounts.count().getOrThrow())
    }

    @Test
    fun `a taken key fails like a real engine and upsert replaces the row`() = runTest {
        val accounts = database.repository<Account, String>("accounts").getOrThrow()
        accounts.insert(steve).getOrThrow()

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, accounts.insert(steve))
        accounts.upsert(steve.copy(level = 4)).getOrThrow()

        assertEquals(4, accounts.findById("steve").getOrThrow()?.level)
        assertTrue(accounts.deleteById("steve").getOrThrow())
        assertEquals(0L, accounts.count().getOrThrow())
    }

    @Test
    fun `a batch with a taken key writes nothing`() = runTest {
        val accounts = database.repository<Account, String>("accounts").getOrThrow()
        accounts.insert(steve).getOrThrow()

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, accounts.insertAll(listOf(alex, steve)))

        assertNull(accounts.findById("alex").getOrThrow())
    }

    @Test
    fun `text keys longer than any engine indexes are refused`() = runTest {
        val accounts = database.repository<Account, String>("accounts").getOrThrow()

        val failure = accounts.insert(steve.copy(id = "x".repeat(256)))

        assertEquals("accounts.id", assertInstanceOf(SculkFailure.InvalidInput::class.java, failure).location)
    }

    @Test
    fun `a transaction spanning two repositories rolls back both when one operation fails`() = runTest {
        val accounts = database.repository<Account, String>("accounts").getOrThrow()
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        accounts.insert(steve).getOrThrow()

        val outcome = database.transaction {
            ledger.insert(Entry(1, "steve", 5))
            accounts.insert(steve)
        }

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, outcome)
        assertEquals(0L, ledger.count().getOrThrow())
    }

    @Test
    fun `a transaction commits when its block returns`() = runTest {
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        val outcome = database.transaction {
            ledger.insert(Entry(1, "steve", 5)).getOrThrow()
            database.transaction { ledger.insert(Entry(2, "steve", 6)).getOrThrow() }.getOrThrow()
            "done"
        }

        assertEquals("done", outcome.getOrThrow())
        assertEquals(2L, ledger.count().getOrThrow())
    }

    @Test
    fun `a cancelled transaction rolls back`() = runTest {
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
    fun `a call from outside the open transaction is refused rather than given made-up isolation`() = runTest {
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transaction = async { database.transaction { inside.complete(Unit).also { release.await() } } }
        inside.await()

        assertThrows<IllegalStateException> { ledger.count() }

        release.complete(Unit)
        transaction.await().getOrThrow()
    }

    @Test
    fun `two entities cannot share a table in the fake`() = runTest {
        database.repository<Entry, Long>("shared").getOrThrow()

        assertThrows<IllegalStateException> { database.repository<Account, String>("shared") }
    }

    @Test
    fun `a closed fake fails every call`() = runTest {
        val ledger = database.repository<Entry, Long>("ledger").getOrThrow()

        database.close()

        assertInstanceOf(SculkFailure.Closed::class.java, ledger.count())
        assertInstanceOf(SculkFailure.Closed::class.java, database.transaction { })
    }

    @Test
    fun `an injected failure fails the matching statement and rolls back its transaction`() = runTest {
        val accounts = database.repository<Account, String>("accounts").getOrThrow()
        val outage = DatabaseFailure.QueryFailed("fake", "insert into accounts", java.sql.SQLException("Connection reset", "08S01"))
        database.faults.failNext(outage, matching = "insert into accounts")

        val outcome = database.transaction {
            accounts.upsert(alex).getOrThrow()
            accounts.insert(steve).getOrThrow()
        }

        assertEquals(outage, outcome)
        assertEquals(0L, accounts.count().getOrThrow())
        accounts.insert(steve).getOrThrow()
    }

    @Test
    fun `an injected timeout is the Timeout a slow statement gives, and a drop is refused`() = runTest {
        val accounts = database.repository<Account, String>("accounts").getOrThrow()
        database.faults.timeOutNext(times = 2)

        assertInstanceOf(SculkFailure.Timeout::class.java, accounts.findById("steve"))
        assertInstanceOf(SculkFailure.Timeout::class.java, database.transaction { })
        assertEquals(null, accounts.findById("steve").getOrThrow())
        assertThrows<IllegalArgumentException> { database.faults.dropNext() }
    }
}
