package studio.sculk.playerdata

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.KSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.Repository
import studio.sculk.data.repository
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.map
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.playerdata.testing.FakePlayerStore
import studio.sculk.testkit.FakeExecutor
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Closing while callers outside the data's own scope still load, change or save profiles. */
class ClosingTest {
    private val coins = PlayerCounter("coins", Profile::coins) { profile, coins -> profile.copy(coins = coins) }
    private val refused = SculkFailure.OperationFailed("save", IllegalStateException("no database"))

    /** A thread that runs what it was given only when the test says so, as a server thread does with its next tick. */
    private class Steps : CoroutineDispatcher() {
        private val queue = ConcurrentLinkedQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue += block
        }

        fun run(most: Int = Int.MAX_VALUE) {
            repeat(most) { (queue.poll() ?: return).run() }
        }
    }

    /** Waits in real time until [done], running [steps] meanwhile. */
    private suspend fun until(steps: Steps? = null, done: () -> Boolean) = withContext(Dispatchers.IO) {
        withTimeout(5.seconds) {
            while (!done()) {
                steps?.run()
                delay(1.milliseconds)
            }
        }
    }

    @Test
    fun `whatever a round of saves had reached when the data closed, it writes nothing over the next owner`() {
        for (reached in 0..8) {
            harness {
                val steps = Steps()
                val profiles = FakePlayerData(scope, store, PlayerDataSettings("test"), failures::add, steps, clock) { Profile() }
                val joining = test.async(Dispatchers.Unconfined) { profiles.join(steve) }
                until(steps) { joining.isCompleted }
                profiles.update(steve) { it.copy(coins = 1) }
                store.failSaves = refused
                val round = test.async(steps) { profiles.saveAll() }
                steps.run(reached)
                profiles.close()
                assertInstanceOf(ProfilesNotSaved::class.java, failures.single())

                store.failSaves = null
                store.put(steve, Profile(coins = 100))
                until(steps) { round.isCompleted }
                assertEquals(100, store.saved(steve)?.coins, "after $reached steps")
            }
        }
    }

    @Test
    fun `a round held up until closing gives up starts no other write`() = harness {
        val settings = PlayerDataSettings("test", closeTimeout = 100.milliseconds, savesAtOnce = 1)
        val profiles = FakePlayerData(scope, store, settings, failures::add, Dispatchers.IO) { Profile() }
        val players = listOf(steve, alex)
        for (player in players) {
            profiles.join(player).getOrThrow()
            profiles.update(player) { it.copy(coins = 1) }
        }
        val held = store.holdSaves()
        val round = test.async(Dispatchers.IO) { profiles.saveAll() }
        until { store.saves == 1 }
        profiles.close()
        assertInstanceOf(ProfilesNotSaved::class.java, failures.single())

        players.forEach { store.put(it, Profile(coins = 100)) }
        held.close()
        round.await()
        // The write that had begun cannot be taken back; the one after it never begins.
        assertEquals(listOf(1L, 100L), players.map { store.saved(it)?.coins }.sortedBy { it })
    }

    /** Has [change] store something for a caller on a thread that then closes the data itself, before it runs anything else. */
    private fun closedByTheCaller(expected: Profile, change: suspend (PlayerData<Profile>) -> SculkResult<*>) = harness {
        val inner = FakePlayerStore(listOf(coins))
        val store = object : PlayerStore<Profile> by inner, CountingStore<Profile> by inner {
            override suspend fun saveCounted(playerId: UUID, profile: Profile, base: Profile): SculkResult<Profile> =
                withContext(Dispatchers.IO) { inner.saveCounted(playerId, profile, base) }

            override suspend fun add(playerId: UUID, counter: PlayerCounter<Profile>, by: Long): SculkResult<Boolean> =
                withContext(Dispatchers.IO) { inner.add(playerId, counter, by) }
        }
        inner.put(steve, Profile())
        val settings = PlayerDataSettings("test", closeTimeout = 2.seconds)
        val profiles = FakePlayerData(scope, store, settings, failures::add, Dispatchers.IO) { Profile() }
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(stats = mapOf("kills" to 1)) }

        val tick = Steps()
        val changing = test.async(tick) { change(profiles) }
        tick.run()
        until { inner.saved(steve) != Profile() }
        profiles.update(steve) { it.copy(stats = mapOf("kills" to 2)) }
        profiles.close()

        assertTrue(failures.isEmpty(), failures.toString())
        assertEquals(expected, inner.saved(steve))
        until(tick) { changing.isCompleted }
        changing.await().getOrThrow()
    }

    private val killed = Profile(stats = mapOf("kills" to 2))

    @Test
    fun `closing on the thread a save resumes on still saves what changed after it`() = closedByTheCaller(killed) { it.save(steve) }

    @Test
    fun `closing on the thread a round of saves resumes on still saves what changed after it`() = closedByTheCaller(killed) { it.saveAll() }

    @Test
    fun `closing on the thread an edit resumes on still saves what changed after it`() =
        closedByTheCaller(killed.copy(coins = 3)) { profiles -> profiles.edit(steve) { it.copy(coins = 3) } }

    @Test
    fun `closing on the thread an increment resumes on still saves what changed after it`() =
        closedByTheCaller(killed.copy(coins = 5)) { it.increment(steve, coins, 5) }

    @Test
    fun `closing before a load began ends the wait of everyone who asked for it`() = harness {
        val profiles = profiles()
        val sessions = sessions()
        // Unconfined, so each asks at once while the load itself waits for its turn.
        val waiting = listOf(
            test.async(Dispatchers.Unconfined) { profiles.load(steve) },
            test.async(Dispatchers.Unconfined) { profiles.edit(steve) { it.copy(coins = 1) } },
            test.async(Dispatchers.Unconfined) { sessions.claimLogin(steve) },
        )
        profiles.close()
        sessions.close()
        test.testScheduler.runCurrent()
        assertEquals(0, store.loads)
        for (call in waiting) {
            assertTrue(call.isCompleted)
            assertInstanceOf(SculkFailure.Closed::class.java, call.await())
        }
    }

    @Test
    fun `an Error in a load fails it for whoever waits`() = runTest {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val scope = SculkScope.root("plugin", FakeExecutor(), uncaught::add)
        val store = object : PlayerStore<Profile> by FakePlayerStore() {
            override suspend fun load(playerId: UUID): SculkResult<Profile?> = throw NoClassDefFoundError("studio/sculk/Missing")
        }
        val profiles = FakePlayerData(scope, store) { Profile() }
        val failure = withContext(Dispatchers.IO) { withTimeout(5.seconds) { profiles.load(steve) } }
        assertInstanceOf(NoClassDefFoundError::class.java, assertInstanceOf(SculkFailure.OperationFailed::class.java, failure).cause)
        scope.close()
    }

    /** Sessions in network mode over [store] and [leases], whose background work runs on [work]. */
    private fun network(store: PlayerStore<Profile>, leases: PlayerLeases, work: CoroutineContext): PlayerSessions<Profile> {
        val settings = PlayerDataSettings("profiles", handoff = HANDOFF)
        val scope = SculkScope.root("a", FakeExecutor()) { throw it }
        return PlayerSessions(scope, settings, store, { Profile() }, { error(it.describe()) }, work, leases = leases)
    }

    private suspend fun Database.owner(leases: PlayerLeases): String? =
        repository<LeaseRow, String>(PlayerLeases.TABLE).getOrThrow().findById(leases.key(steve)).getOrThrow()?.owner

    @Test
    fun `closing while a profile is read lets go of the lease taken for it`() = runTest {
        val database = FakeDatabase()
        val inner = PlayerStore.sql<Profile>(database, "profiles").getOrThrow()
        val reading = CompletableDeferred<Unit>()
        val store = object : PlayerStore<Profile> by inner, SqlBacked by (inner as SqlBacked) {
            override suspend fun load(playerId: UUID): SculkResult<Profile?> {
                reading.complete(Unit)
                awaitCancellation()
            }
        }
        val leases = PlayerLeases.open(store, HANDOFF, port = 25565).getOrThrow()
        // Unconfined, so the load ends inside the cancellation, before closing looks for leases.
        val sessions = network(store, leases, Dispatchers.Unconfined)
        val loading = async(Dispatchers.Unconfined) { sessions.load(steve) }
        reading.await()
        assertEquals("a", database.owner(leases))
        sessions.close()
        assertInstanceOf(SculkFailure.Closed::class.java, loading.await())
        assertNull(database.owner(leases))
    }

    @Test
    fun `closing while a lease is being taken lets go of it`() = runTest {
        val taken = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        val fake = FakeDatabase()
        val database = object : Database by fake {
            override suspend fun <T : Any, K : Any> repository(
                entity: KSerializer<T>,
                id: KSerializer<K>,
                table: String,
            ): SculkResult<Repository<T, K>> = fake.repository(entity, id, table).map { rows ->
                if (table == PlayerLeases.TABLE) Answering(rows, taken, answer) else rows
            }
        }
        val store = PlayerStore.sql<Profile>(database, "profiles").getOrThrow()
        val leases = PlayerLeases.open(store, HANDOFF, port = 25565).getOrThrow()
        val sessions = network(store, leases, Dispatchers.IO)
        val loading = async(Dispatchers.IO) { sessions.load(steve) }
        taken.await()
        val closing = async(Dispatchers.IO) { sessions.close() }
        until { sessions.isClosed }
        answer.complete(Unit)
        closing.await()
        assertInstanceOf(SculkFailure.Closed::class.java, loading.await())
        assertNull(fake.owner(leases))
    }

    /** [rows] whose inserts are stored at once, reported by [taken], and answered only after [answer]. */
    private class Answering<T : Any, K : Any>(
        private val rows: Repository<T, K>,
        private val taken: CompletableDeferred<Unit>,
        private val answer: CompletableDeferred<Unit>,
    ) : Repository<T, K> by rows {
        override suspend fun insert(entity: T): SculkResult<Unit> = rows.insert(entity).also {
            taken.complete(Unit)
            answer.await()
        }
    }

    private companion object {
        val HANDOFF = PlayerHandoff("a", lease = 60.seconds)
    }
}
