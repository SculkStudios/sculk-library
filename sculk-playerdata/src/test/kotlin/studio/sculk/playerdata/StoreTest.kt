package studio.sculk.playerdata

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.data.Database
import studio.sculk.data.Id
import studio.sculk.data.repository
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

@Serializable
data class Account(@Id val uuid: String, val coins: Long = 0)

@Serializable
data class Ratio(val value: Double)

class StoreTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }

    @AfterEach
    fun close() = scope.close()

    // Real time: the pool's threads and the file system are not on the test scheduler.
    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun sqlite(): Database = Database.open(scope, Sqlite.file(directory.resolve("data.db"))).getOrThrow()

    @Test
    fun `the SQL store keeps a profile of any shape as one row per player`() = real {
        val store = PlayerStore.sql<Profile>(sqlite(), "profiles").getOrThrow()
        assertNull(store.load(steve).getOrThrow())
        val profile = Profile(coins = 5, stats = mapOf("kills" to 3, "deaths" to 1))
        store.save(steve, profile).getOrThrow()
        store.save(steve, profile.copy(coins = 6)).getOrThrow()
        assertEquals(profile.copy(coins = 6), store.load(steve).getOrThrow())
        assertNull(store.load(alex).getOrThrow())
    }

    @Test
    fun `the SQL store fails to load a row that is not a profile instead of returning nothing`() = real {
        val database = sqlite()
        val store = PlayerStore.sql<Profile>(database, "profiles").getOrThrow()
        val rows = database.repository(StoredProfile.serializer(), String.serializer(), "profiles").getOrThrow()
        rows.upsert(StoredProfile(steve.toString(), "{ not json", 0)).getOrThrow()
        assertInstanceOf(SculkFailure.InvalidInput::class.java, store.load(steve))
    }

    @Test
    fun `the SQL store refuses a profile larger than a TEXT column on every engine`() = real {
        val store = PlayerStore.sql<Profile>(sqlite(), "profiles").getOrThrow()
        val huge = Profile(stats = (1..10_000).associate { "statistic-$it" to it })
        assertInstanceOf(SculkFailure.InvalidInput::class.java, store.save(steve, huge))
        assertNull(store.load(steve).getOrThrow())
    }

    @Test
    fun `the row store keeps profile fields as columns and refuses a profile holding another player's key`() = real {
        val accounts = sqlite().repository<Account, String>("accounts").getOrThrow()
        val store = PlayerStore.rows(accounts, key = UUID::toString, keyOf = Account::uuid)
        store.save(steve, Account(steve.toString(), coins = 9)).getOrThrow()
        assertEquals(9, store.load(steve).getOrThrow()?.coins)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, store.save(alex, Account(steve.toString(), coins = 1)))
        assertEquals(9, accounts.findById(steve.toString()).getOrThrow()?.coins)
    }

    @Test
    fun `the file store replaces a player's file whole and leaves no temporary file`() = real {
        val folder = directory.resolve("players")
        val store = PlayerStore.files<Profile>(folder)
        assertNull(store.load(steve).getOrThrow())
        store.save(steve, Profile(coins = 1)).getOrThrow()
        store.save(steve, Profile(coins = 2)).getOrThrow()
        assertEquals(Profile(coins = 2), store.load(steve).getOrThrow())
        assertEquals(listOf("$steve.json"), folder.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `the file store fails on a file that is not a profile`() = real {
        val store = PlayerStore.files<Profile>(directory)
        Files.writeString(directory.resolve("$steve.json"), "[1, 2")
        assertInstanceOf(SculkFailure.InvalidInput::class.java, store.load(steve))
    }

    @Test
    fun `the JSON codec ignores removed fields, fills new ones from defaults and refuses values JSON cannot hold`() {
        val codec = PlayerCodec.json(Profile.serializer())
        assertEquals(Profile(coins = 3), codec.decode("""{"coins":3,"removed":true}""").getOrThrow())

        assertInstanceOf(SculkFailure.InvalidInput::class.java, PlayerCodec.json(Ratio.serializer()).encode(Ratio(Double.NaN)))
    }

    @Test
    fun `profiles saved through player data on SQLite are there when the data opens again`() = real {
        val database = sqlite()
        val store = PlayerStore.sql<Profile>(database, "profiles").getOrThrow()
        val first = FakePlayerData(scope, store) { Profile() }
        first.join(steve).getOrThrow()
        first.update(steve) { it.copy(coins = 77) }
        first.close()
        assertTrue(first.isClosed)

        val second = FakePlayerData(scope, store) { Profile() }
        second.join(steve).getOrThrow()
        assertEquals(77, second[steve].coins)
        assertFalse(second.isClosed)
    }
}
