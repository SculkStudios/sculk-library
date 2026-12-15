package studio.sculk.playerdata

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.repository
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import java.util.UUID

/** Player data called inside a transaction the caller opened on the database the profiles are in. */
class CallerTransactionTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("server", FakeExecutor()) { throw it }
    private val votes = PlayerCounter("votes", Voter::votes) { voter, votes -> voter.copy(votes = votes) }

    @AfterEach
    fun close() = scope.close()

    private suspend fun sqlite(name: String): Database = Database.open(scope, Sqlite.file(directory.resolve("$name.db"), name)).getOrThrow()

    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private fun <T : Any> sessions(store: PlayerStore<T>, default: (UUID) -> T): PlayerSessions<T> =
        PlayerSessions(scope.child("sessions-${UUID.randomUUID()}"), PlayerDataSettings("profiles"), store, default)

    private suspend fun counted(database: Database): PlayerStore<Voter> = PlayerStore.rows(
        database,
        database.repository<Voter, String>("voters").getOrThrow(),
        UUID::toString,
        Voter::uuid,
        listOf(votes),
    )

    private suspend fun <T : Any> assertRefused(database: Database, call: suspend () -> SculkResult<T>) {
        val outcome = database.transaction {
            val refused = assertInstanceOf(SculkFailure.OperationFailed::class.java, call())
            assertTrue("transaction" in refused.describe(), refused.describe())
            "carried on"
        }
        assertInstanceOf(SculkFailure.OperationFailed::class.java, outcome, "the refusal fails the transaction it was called in")
    }

    @Test
    fun `a save refused inside a caller's transaction leaves the profile changed, so the next save stores it`() = real {
        for (database in listOf(sqlite("profiles"), FakeDatabase())) {
            val store = PlayerStore.sql<Profile>(database, "profiles").getOrThrow()
            val profiles = sessions(store) { Profile() }
            profiles.claim(steve).getOrThrow()
            profiles.update(steve) { it.copy(coins = 50) }

            assertRefused(database) { profiles.save(steve) }
            assertRefused(database) { profiles.saveAll() }
            assertEquals(null, store.load(steve).getOrThrow())

            profiles.save(steve).getOrThrow()
            assertEquals(50, store.load(steve).getOrThrow()?.coins, database.name)
        }
    }

    @Test
    fun `an edit or an increment refused inside a caller's transaction changes neither memory nor the store`() = real {
        for (database in listOf(sqlite("voters"), FakeDatabase())) {
            val store = counted(database)
            val voters = sessions(store) { Voter(it.toString()) }
            voters.claim(steve).getOrThrow()
            voters.edit(steve) { it.copy(votes = 1) }.getOrThrow()

            assertRefused(database) { voters.increment(steve, votes, 5) }
            assertRefused(database) { voters.increment(alex, votes, 5) }
            assertRefused(database) { voters.edit(steve) { it.copy(title = "voter") } }

            assertEquals(Voter(steve.toString(), votes = 1), voters[steve])
            assertEquals(Voter(steve.toString(), votes = 1), store.load(steve).getOrThrow())
            assertEquals(null, store.load(alex).getOrThrow())
            voters.increment(steve, votes, 5).getOrThrow()
            assertEquals(6, voters[steve].votes)
        }
    }

    @Test
    fun `a row store that was not given its database refuses a save inside a transaction on it too`() = real {
        val database = sqlite("rows")
        val store = PlayerStore.rows(database.repository<Voter, String>("voters").getOrThrow(), UUID::toString, Voter::uuid)
        val voters = sessions(store) { Voter(it.toString()) }
        voters.claim(steve).getOrThrow()
        voters.update(steve) { it.copy(title = "voter") }

        assertRefused(database) { voters.save(steve) }
    }

    @Test
    fun `a transaction on another database does not stop a save`() = real {
        val store = PlayerStore.sql<Profile>(sqlite("profiles"), "profiles").getOrThrow()
        val profiles = sessions(store) { Profile() }
        profiles.claim(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = 50) }

        sqlite("other").transaction { profiles.save(steve).getOrThrow() }.getOrThrow()

        assertEquals(50, store.load(steve).getOrThrow()?.coins)
    }
}
