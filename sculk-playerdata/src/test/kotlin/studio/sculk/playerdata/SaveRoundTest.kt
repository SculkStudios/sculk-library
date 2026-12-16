@file:OptIn(ExperimentalCoroutinesApi::class)

package studio.sculk.playerdata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.DatabaseFailure
import studio.sculk.data.DatabaseStats
import studio.sculk.data.TransactionOptions
import studio.sculk.data.repository
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.playerdata.testing.FakePlayerStore
import studio.sculk.testkit.FakeExecutor
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SaveRoundTest {
    private fun settings(savesAtOnce: Int? = null, closeTimeout: Duration = 10.seconds) =
        PlayerDataSettings("test", closeTimeout = closeTimeout, savesAtOnce = savesAtOnce)

    private fun player(index: Int) = UUID(0, index + 1L)

    private suspend fun Harness.changed(store: PlayerStore<Profile>, settings: PlayerDataSettings, players: Int): FakePlayerData<Profile> {
        val profiles = FakePlayerData(scope, store, settings, failures::add, work, clock) { Profile() }
        repeat(players) { index ->
            profiles.join(player(index)).getOrThrow()
            profiles.update(player(index)) { it.copy(coins = 1) }
        }
        return profiles
    }

    @Test
    fun `a round writes as many players at once as the settings allow and no more`() {
        val took = listOf(1, 4).associateWith { limit ->
            var millis = 0L
            harness {
                val store = SlowStore { 50.milliseconds }
                val profiles = changed(store, settings(limit), players = 300)
                val started = test.currentTime
                profiles.saveAll().getOrThrow()
                millis = test.currentTime - started
                assertEquals(limit, store.mostAtOnce)
                assertEquals(300, store.stored.size)
                assertEquals(300, store.saves.get(), "the same writes, only side by side")
            }
            millis
        }
        assertEquals(mapOf(1 to 15_000L, 4 to 3_750L), took)
    }

    @Test
    fun `closing writes several players at once, so more of them fit in its timeout`() = harness {
        // Every write waits until four are running, so writing one after another never gets past the first.
        val store = MeetingStore(expected = 4)
        val profiles = changed(store, settings(savesAtOnce = 4, closeTimeout = 3.seconds), players = 8)
        profiles.close()
        assertTrue(failures.isEmpty(), failures.toString())
        assertEquals(8, store.stored.size)
    }

    @Test
    fun `a player saved from elsewhere during a round is never written twice at once`() = harness {
        val store = SlowStore { 50.milliseconds }
        val profiles = changed(store, settings(savesAtOnce = 4), players = 12)
        val round = test.async { profiles.saveAll() }
        repeat(20) { change ->
            repeat(12) { index ->
                profiles.update(player(index)) { it.copy(coins = change + 2L) }
                test.launch { profiles.save(player(index)) }
            }
            delay(10.milliseconds)
        }
        round.await().getOrThrow()
        profiles.saveAll().getOrThrow()
        assertEquals(0, store.overlaps.get())
        repeat(12) { assertEquals(21, store.stored[player(it)]?.coins) }
    }

    @Test
    fun `the players a round could not save are named in the same order whichever write fails first`() {
        val named = listOf(1, 8).map { limit ->
            var failure: ProfilesNotSaved? = null
            harness {
                // Later writes end sooner, so eight at once fail in about the opposite order of one at a time.
                val started = AtomicInteger()
                val store = SlowStore(fail = true) { (500 - started.incrementAndGet() * 10).milliseconds }
                val profiles = changed(store, settings(limit), players = 24)
                failure = assertInstanceOf(ProfilesNotSaved::class.java, profiles.saveAll())
            }
            checkNotNull(failure)
        }
        assertEquals(24, named[0].players.size)
        assertEquals(named[0].players, named[1].players)
        named.forEach { assertTrue("${it.players.first()}" in it.reason.describe(), it.reason.describe()) }
    }

    @Test
    fun `a store that gives up by a timeout of its own fails that player's save and no other's`() = harness {
        val store = object : PlayerStore<Profile> by FakePlayerStore() {
            val stored = ConcurrentHashMap<UUID, Profile>()

            override suspend fun save(playerId: UUID, profile: Profile): SculkResult<Unit> {
                if (playerId == player(1)) withTimeout(10.milliseconds) { delay(1.seconds) }
                stored[playerId] = profile
                return SculkResult.ok()
            }
        }
        val profiles = changed(store, settings(savesAtOnce = 2), players = 6)
        val failure = assertInstanceOf(ProfilesNotSaved::class.java, profiles.saveAll())
        assertEquals(listOf(player(1)), failure.players)
        assertEquals(5, store.stored.size)
    }

    @Test
    fun `a store that cancels the job it runs in fails that player's save and no other's`() = harness {
        val store = SelfCancellingStore()
        val profiles = changed(store, settings(savesAtOnce = 1), players = 3)
        val failure = assertInstanceOf(ProfilesNotSaved::class.java, profiles.saveAll())
        assertEquals(listOf(store.cancelledFor), failure.players)
        assertEquals(2, store.stored.size)
        profiles.saveAll().getOrThrow()
        assertEquals(3, store.stored.size, "the profile stayed changed, so the next round writes it")
    }

    @Test
    fun `a store that cancels the job it runs in while the data closes is reported and the others are saved`() = harness {
        val store = SelfCancellingStore()
        val profiles = changed(store, settings(savesAtOnce = 1), players = 3)
        profiles.close()
        val failure = assertInstanceOf(ProfilesNotSaved::class.java, failures.single())
        assertEquals(listOf(store.cancelledFor), failure.players)
        assertEquals(2, store.stored.size)
    }

    @Test
    fun `cancelling the caller of a round ends it without calling anything saved`() = harness {
        val store = SlowStore { 50.milliseconds }
        val profiles = changed(store, settings(savesAtOnce = 1), players = 2)
        val round = test.async { profiles.saveAll() }
        test.testScheduler.runCurrent()
        assertEquals(1, store.saves.get())
        round.cancel()
        assertThrows<CancellationException> { round.await() }
        assertTrue(store.stored.isEmpty())
        profiles.saveAll().getOrThrow()
        assertEquals(2, store.stored.size)
    }

    @Test
    fun `a change still being computed when the data closes is refused rather than accepted and lost`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.join(alex).getOrThrow()
        val computing = CountDownLatch(2)
        val closed = CountDownLatch(1)
        val change = { profile: Profile ->
            computing.countDown()
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            profile.copy(coins = 7)
        }
        val updating = test.async(Dispatchers.IO) { runCatching { profiles.update(steve, change) } }
        val editing = test.async(Dispatchers.IO) { profiles.edit(alex, change) }
        assertTrue(computing.await(5, TimeUnit.SECONDS))
        profiles.close()
        closed.countDown()

        val refused = assertInstanceOf(IllegalStateException::class.java, updating.await().exceptionOrNull())
        assertEquals("'test' player data is closed.", refused.message)
        assertInstanceOf(SculkFailure.Closed::class.java, editing.await())
        assertTrue(store.all.isEmpty())
    }

    @Test
    fun `an edit whose profile loads only while the data closes is refused and writes nothing`() = harness {
        val loading = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val profiles = FakePlayerData(scope, store, settings(), failures::add, Dispatchers.IO) { id ->
            if (id == steve) {
                loading.countDown()
                assertTrue(gate.await(5, TimeUnit.SECONDS))
            }
            Profile()
        }
        profiles.join(alex).getOrThrow()
        profiles.update(alex) { it.copy(coins = 1) }
        val saves = store.holdSaves()
        val editing = test.async(Dispatchers.IO) { profiles.edit(steve) { it.copy(coins = it.coins + 1) } }
        assertTrue(loading.await(5, TimeUnit.SECONDS))

        val closing = test.async(Dispatchers.IO) { profiles.close() }
        // The last saves have begun, so every copy that was loaded by now is sealed.
        withContext(Dispatchers.IO) { withTimeout(5.seconds) { while (store.saves == 0) delay(1.milliseconds) } }
        gate.countDown()
        assertInstanceOf(SculkFailure.Closed::class.java, withContext(Dispatchers.IO) { withTimeout(5.seconds) { editing.await() } })
        saves.close()
        closing.await()
        assertEquals(setOf(alex), store.all.keys)
    }

    @Test
    fun `a round survives the only profile leaving memory as it begins`() = harness {
        // A load that fails takes its entry out again, so the map goes from one entry to none over and over.
        store.failLoads = SculkFailure.OperationFailed("load", IllegalStateException("no database"))
        val profiles = FakePlayerData(scope, store, settings(), failures::add, Dispatchers.IO, clock) { Profile() }
        val done = AtomicBoolean()
        val leaving = test.async(Dispatchers.IO) { while (!done.get()) profiles.load(steve) }
        try {
            withContext(Dispatchers.Default) { repeat(300_000) { profiles.saveAll().getOrThrow() } }
        } finally {
            done.set(true)
            leaving.await()
        }
    }

    @Test
    fun `a save that throws an Error fails that player alone and closing still saves the others`() = harness {
        val broken = player(0)
        val inner = FakePlayerStore<Profile>()
        val store = object : PlayerStore<Profile> by inner {
            override suspend fun save(playerId: UUID, profile: Profile): SculkResult<Unit> {
                if (playerId == broken) throw NoClassDefFoundError("studio/sculk/Missing")
                return inner.save(playerId, profile)
            }
        }
        val profiles = changed(store, settings(), players = 4)
        profiles.close()
        val failure = assertInstanceOf(ProfilesNotSaved::class.java, failures.single())
        assertEquals(listOf(broken), failure.players)
        assertInstanceOf(NoClassDefFoundError::class.java, failure.reason.cause)
        assertEquals(setOf(player(1), player(2), player(3)), inner.all.keys)
    }

    @Test
    fun `a round leaves half of a database's connections free and writes one by one where it cannot tell`() = runTest {
        suspend fun limit(connections: Int, asked: Int? = null): Int =
            savesAtOnce(settings(asked), PlayerStore.sql<Profile>(Pooled(connections), "profiles").getOrThrow())
        assertEquals(1, limit(connections = 1), "SQLite")
        assertEquals(1, limit(connections = 2))
        assertEquals(2, limit(connections = 5))
        assertEquals(4, limit(connections = 10))
        assertEquals(4, limit(connections = 50))
        assertEquals(8, limit(connections = 10, asked = 8))
        assertEquals(1, limit(connections = 1, asked = 8), "more would only queue for the one connection")
        assertEquals(1, savesAtOnce(settings(), FakePlayerStore<Profile>()))
        assertEquals(6, savesAtOnce(settings(6), FakePlayerStore<Profile>()))
        assertThrows<IllegalArgumentException> { settings(0) }
    }

    @Test
    fun `closing lets go of no lease while a write still runs`() = runTest {
        withContext(Dispatchers.Default) {
            val database = Pooled(connections = 10)
            val gate = CompletableDeferred<Unit>()
            val writing = CompletableDeferred<Unit>()
            val inner = PlayerStore.sql<Profile>(database, "profiles").getOrThrow()
            val store = object : PlayerStore<Profile> by inner, SqlBacked by (inner as SqlBacked) {
                override suspend fun save(playerId: UUID, profile: Profile): SculkResult<Unit> {
                    if (playerId == steve) {
                        writing.complete(Unit)
                        gate.await()
                    }
                    return inner.save(playerId, profile)
                }
            }
            val handoff = PlayerHandoff("a", lease = 60.seconds)
            val leases = PlayerLeases.open(store, handoff, port = 25565).getOrThrow()
            val scope = SculkScope.root("a", FakeExecutor()) { throw it }
            val settings = PlayerDataSettings("profiles", handoff = handoff, savesAtOnce = 4)
            val sessions = PlayerSessions(scope, settings, store, { Profile() }, { throw SculkFailureException(it) }, leases = leases)
            for (id in listOf(steve, alex)) {
                sessions.claim(id).getOrThrow()
                sessions.update(id) { it.copy(coins = 5) }
            }
            val rows = database.repository<LeaseRow, String>(PlayerLeases.TABLE).getOrThrow()
            suspend fun owner(id: UUID) = rows.findById(leases.key(id)).getOrThrow()?.owner

            val closing = async(Dispatchers.IO) { sessions.close() }
            withTimeout(5.seconds) {
                writing.await()
                while (inner.load(alex).getOrThrow() == null) delay(5.milliseconds)
            }
            assertEquals(listOf("a", "a"), listOf(owner(steve), owner(alex)), "alex was written, steve was not")
            gate.complete(Unit)
            withTimeout(5.seconds) { closing.await() }
            assertEquals(5, inner.load(steve).getOrThrow()?.coins)
            assertNull(owner(steve))
            assertNull(owner(alex))
        }
    }

    @Test
    fun `a save with counters that a deadlock rolled back runs again`() = runTest {
        val database = FakeDatabase()
        val votes = PlayerCounter("votes", Voter::votes) { voter, votes -> voter.copy(votes = votes) }
        val voters = database.repository<Voter, String>("voters").getOrThrow()
        val store = PlayerStore.rows(database, voters, key = UUID::toString, keyOf = Voter::uuid, counters = listOf(votes))
        database.faults.failNext(
            DatabaseFailure.Conflict("fake", "insert into voters", SQLException("deadlock")),
            matching = "insert into voters",
        )

        @Suppress("UNCHECKED_CAST")
        val counting = store as CountingStore<Voter>
        val saved = counting.saveCounted(steve, Voter(steve.toString(), votes = 3), Voter(steve.toString()))

        assertEquals(3, saved.getOrThrow().votes)
        assertEquals(3, voters.findById(steve.toString()).getOrThrow()?.votes)
    }
}

/** A store whose writes each take [time]; [fail] makes them fail, naming their player. */
private class SlowStore(private val fail: Boolean = false, private val time: () -> Duration) : PlayerStore<Profile> {
    val stored = ConcurrentHashMap<UUID, Profile>()
    val saves = AtomicInteger()
    val overlaps = AtomicInteger()
    private val running = ConcurrentHashMap.newKeySet<UUID>()

    @Volatile var mostAtOnce = 0

    override suspend fun load(playerId: UUID): SculkResult<Profile?> = SculkResult.success(stored[playerId])

    override suspend fun save(playerId: UUID, profile: Profile): SculkResult<Unit> {
        saves.incrementAndGet()
        if (!running.add(playerId)) overlaps.incrementAndGet()
        mostAtOnce = maxOf(mostAtOnce, running.size)
        delay(time())
        running -= playerId
        if (fail) return SculkFailure.OperationFailed("write $playerId", IllegalStateException("refused"))
        stored[playerId] = profile
        return SculkResult.ok()
    }
}

/** A store that cancels the job its first write runs in. */
private class SelfCancellingStore : PlayerStore<Profile> {
    val stored = ConcurrentHashMap<UUID, Profile>()

    @Volatile var cancelledFor: UUID? = null

    override suspend fun load(playerId: UUID): SculkResult<Profile?> = SculkResult.success(null)

    override suspend fun save(playerId: UUID, profile: Profile): SculkResult<Unit> {
        if (cancelledFor == null) {
            cancelledFor = playerId
            currentCoroutineContext().cancel()
            currentCoroutineContext().ensureActive()
        }
        stored[playerId] = profile
        return SculkResult.ok()
    }
}

/** A store whose writes wait until [expected] of them run at once. */
private class MeetingStore(private val expected: Int) : PlayerStore<Profile> {
    val stored = ConcurrentHashMap<UUID, Profile>()
    private val arrived = AtomicInteger()
    private val met = CompletableDeferred<Unit>()

    override suspend fun load(playerId: UUID): SculkResult<Profile?> = SculkResult.success(null)

    override suspend fun save(playerId: UUID, profile: Profile): SculkResult<Unit> {
        if (arrived.incrementAndGet() == expected) met.complete(Unit)
        met.await()
        stored[playerId] = profile
        return SculkResult.ok()
    }
}

/**
 * A database in memory that reports a pool of [connections] and, as a pool does, runs transactions side by
 * side: they commit statement by statement, since the fake itself has room for one at a time.
 */
private class Pooled(private val connections: Int, private val inner: FakeDatabase = FakeDatabase()) : Database by inner {
    override fun stats(): DatabaseStats = DatabaseStats(connections, 0, connections, 0, 0, 0)

    override suspend fun <R> transaction(options: TransactionOptions, block: suspend () -> R): SculkResult<R> = try {
        SculkResult.success(block())
    } catch (failed: SculkFailureException) {
        failed.failure
    }

    override suspend fun <R> transaction(block: suspend () -> R): SculkResult<R> = transaction(TransactionOptions.DEFAULT, block)
}
