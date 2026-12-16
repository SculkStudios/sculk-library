package studio.sculk.playerdata

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.Id
import studio.sculk.data.repository
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.FakeNetwork
import studio.sculk.time.SculkClock
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Serializable
data class Voter(@Id val uuid: String, val votes: Long = 0, val title: String = "")

/** Two or more servers on one SQLite file, each with its own pool, scope and server id, in real time. */
class NetworkTest {
    @TempDir
    lateinit var directory: Path

    private val scopes = CopyOnWriteArrayList<SculkScope>()
    private val failures = CopyOnWriteArrayList<SculkFailure>()
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach
    fun close() {
        scopes.reversed().forEach { it.close() }
        background.cancel()
    }

    private fun real(block: suspend CoroutineScope.() -> Unit) =
        runTest(timeout = 60.seconds) { withContext(Dispatchers.Default) { block() } }

    /** A wall clock [ahead] of this machine's, as a server whose clock runs ahead, or one that slept through a lease. */
    private fun clock(ahead: Duration = Duration.ZERO) = object : SculkClock {
        override fun now(): Instant = Instant.now().plusMillis(ahead.inWholeMilliseconds)

        override fun monotonicNanos(): Long = System.nanoTime()
    }

    private suspend fun database(name: String): Database {
        val scope = SculkScope.root(name, FakeExecutor()) { throw it }.also(scopes::add)
        return Database.open(scope, Sqlite.file(directory.resolve("network.db"), name)).getOrThrow()
    }

    private suspend fun <T : Any> server(
        id: String,
        store: PlayerStore<T>,
        clock: SculkClock = clock(),
        loadTimeout: Duration = 5.seconds,
        handoff: PlayerHandoff = PlayerHandoff(id, lease = 3.seconds),
        poll: Duration = 1.seconds,
        default: (UUID) -> T,
    ): PlayerSessions<T> {
        val scope = SculkScope.root("server-$id", FakeExecutor()) { throw it }.also(scopes::add)
        val leases = PlayerLeases.open(store, handoff, port = 25565, clock = clock).getOrThrow()
        val settings = PlayerDataSettings("profiles", loadTimeout = loadTimeout, handoff = handoff)
        return PlayerSessions(scope, settings, store, default, failures::add, Dispatchers.IO, clock, leases, poll)
    }

    /** A plugin scope for ready handlers, closed after the test. */
    private fun handlers(): SculkScope = SculkScope.root("handlers", FakeExecutor()) { throw it }.also(scopes::add)

    private suspend fun profiles(name: String): PlayerStore<Profile> = PlayerStore.sql<Profile>(database(name), "profiles").getOrThrow()

    /** A session on a server: the login's hold and the joined player's. */
    private class Session(val login: SculkHandle, val player: Any)

    /** Logs [id] in and joins them as the Paper binding does, with no other server holding their profile. */
    private suspend fun <T : Any> PlayerSessions<T>.join(id: UUID): Session {
        val login = claimLogin(id).getOrThrow()
        assertNotNull(find(id), "a profile no other server holds loads during the login")
        val player = Any()
        assertTrue(attach(player, id) { failures += it })
        return Session(login, player)
    }

    private fun <T : Any> PlayerSessions<T>.quit(session: Session) {
        detach(session.player)
        session.login.close()
    }

    // A proxy moving a player from a to b finishes b's login and join before it disconnects them from a,
    // so b's claimLogin and attach must both end while a still holds the profile.
    @Test
    fun `a player switching servers through a proxy joins first and then gets what the old server saved on quit`() = real {
        val gate = CompletableDeferred<Unit>()
        val a = server("a", GatedStore(profiles("a"), gate)) { Profile() }
        val b = server("b", profiles("b")) { Profile() }
        val onA = a.join(steve)
        a.update(steve) { it.copy(coins = 10) }

        val login = withTimeout(1.seconds) { b.claimLogin(steve).getOrThrow() }
        val player = Any()
        assertTrue(b.attach(player, steve) { failures += it })
        assertNull(b.find(steve), "the profile is still held by a")
        assertThrows(IllegalStateException::class.java) { b[steve] }
        val arriving = background.async { b.load(steve) }

        a.quit(onA)
        delay(500.milliseconds)
        assertFalse(arriving.isCompleted, "b waits while a's quit save runs")
        gate.complete(Unit)
        assertEquals(10, withTimeout(3.seconds) { arriving.await() }.getOrThrow().coins)
        assertEquals(10, b[steve].coins)
        assertNull(a.find(steve), "a let the profile go")
        b.detach(player)
        login.close()
        assertTrue(failures.isEmpty(), failures.toString())
    }

    // Leased for 30 seconds, so the pass that hands over idle profiles comes after 10: only the quit itself can be in time.
    @Test
    fun `a change made while the quit save runs is stored and handed over with it`() = real {
        val saving = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val a = server("a", GatedStore(profiles("a"), gate, saving), handoff = PlayerHandoff("a", lease = 30.seconds)) { Profile() }
        val b = server("b", profiles("b"), handoff = PlayerHandoff("b", lease = 30.seconds)) { Profile() }
        val onA = a.join(steve)
        a.update(steve) { it.copy(coins = 10) }
        val login = b.claimLogin(steve).getOrThrow()
        val player = Any()
        assertTrue(b.attach(player, steve) { failures += it })

        a.quit(onA)
        withTimeout(3.seconds) { saving.await() }
        a.update(steve) { it.copy(coins = it.coins + 5) }
        gate.complete(Unit)

        assertEquals(15, withTimeout(3.seconds) { b.load(steve) }.getOrThrow().coins)
        assertNull(a.find(steve), "a let the profile go")
        b.detach(player)
        login.close()
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a ready handler on the new server runs once, after the old server quit and handed the profile over`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val b = server("b", profiles("b")) { Profile() }
        val ready = CopyOnWriteArrayList<Long>()
        b.onReady(handlers()) { _, profile -> ready += profile.coins }
        val onA = a.join(steve)
        a.update(steve) { it.copy(coins = 12) }

        val login = b.claimLogin(steve).getOrThrow()
        val player = Any()
        assertTrue(b.attach(player, steve) { failures += it })
        delay(500.milliseconds)
        assertTrue(ready.isEmpty(), "not ready while a still holds the profile")

        a.quit(onA)
        assertEquals(12, withTimeout(3.seconds) { b.load(steve) }.getOrThrow().coins)
        delay(200.milliseconds)
        assertEquals(listOf(12L), ready)
        b.detach(player)
        login.close()
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a player who leaves before their profile arrives is never reported ready`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val b = server("b", profiles("b")) { Profile() }
        val ready = CopyOnWriteArrayList<UUID>()
        b.onReady(handlers()) { id, _ -> ready += id }
        val onA = a.join(steve)

        val login = b.claimLogin(steve).getOrThrow()
        val player = Any()
        assertTrue(b.attach(player, steve) { failures += it })
        b.detach(player)
        login.close()
        a.quit(onA)
        delay(1_500.milliseconds)

        assertTrue(ready.isEmpty(), ready.toString())
        assertNull(b.find(steve), "b did not take the profile of a player who left")
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a player who rejoins the server they just left gets their copy during the login`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val session = a.join(steve)
        a.update(steve) { it.copy(coins = 4) }
        a.quit(session)

        val again = withTimeout(1.seconds) { a.claimLogin(steve).getOrThrow() }
        assertEquals(4, a.find(steve)?.coins)
        again.close()
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a joined player whose profile does not arrive within the load timeout of the join is refused`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val b = server("b", profiles("b"), loadTimeout = 1.seconds) { Profile() }
        a.join(steve)

        val login = b.claimLogin(steve).getOrThrow()
        // Before the join the wait has no limit of its own: the proxy may still be configuring the player.
        delay(1_500.milliseconds)
        val refused = CompletableDeferred<SculkFailure>()
        val joined = System.nanoTime()
        assertTrue(b.attach(Any(), steve) { refused.complete(it) })
        val failure = assertInstanceOf(SculkFailure.Timeout::class.java, withTimeout(5.seconds) { refused.await() })
        val tookMillis = (System.nanoTime() - joined) / 1_000_000
        assertTrue(tookMillis in 900..3_000, "refused $tookMillis ms after the join")
        assertTrue("'a'" in failure.operation, failure.operation)
        assertNull(b.find(steve))
        login.close()
    }

    @Test
    fun `a profile let go right after the join arrives, however long the login took before it`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val b = server("b", profiles("b"), loadTimeout = 1.seconds) { Profile() }
        val onA = a.join(steve)
        a.update(steve) { it.copy(coins = 9) }

        val login = b.claimLogin(steve).getOrThrow()
        delay(1_500.milliseconds)
        assertTrue(b.attach(Any(), steve) { failures += it })
        a.quit(onA)

        assertEquals(9, withTimeout(3.seconds) { b.load(steve) }.getOrThrow().coins)
        login.close()
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a second login of a joined player waiting for their profile does not extend that wait`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val b = server("b", profiles("b"), loadTimeout = 1.seconds) { Profile() }
        a.join(steve)
        val login = b.claimLogin(steve).getOrThrow()
        val refused = CompletableDeferred<SculkFailure>()
        val joined = System.nanoTime()
        assertTrue(b.attach(Any(), steve) { refused.complete(it) })

        // Refused by another plugin's login gate, say, after its preload.
        b.claimLogin(steve).getOrThrow().close()

        assertInstanceOf(SculkFailure.Timeout::class.java, withTimeout(5.seconds) { refused.await() })
        val tookMillis = (System.nanoTime() - joined) / 1_000_000
        assertTrue(tookMillis in 900..3_000, "refused $tookMillis ms after the join")
        login.close()
    }

    @Test
    fun `a joined player who leaves while waiting gives the wait back to the login still open`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val b = server("b", profiles("b"), loadTimeout = 1.seconds) { Profile() }
        val onA = a.join(steve)
        a.update(steve) { it.copy(coins = 5) }
        val login = b.claimLogin(steve).getOrThrow()
        val first = Any()
        assertTrue(b.attach(first, steve) { failures += it })
        b.detach(first)

        delay(1_500.milliseconds)
        assertTrue(b.attach(Any(), steve) { failures += it })
        a.quit(onA)

        assertEquals(5, withTimeout(3.seconds) { b.load(steve) }.getOrThrow().coins)
        login.close()
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a player who joins at the moment their profile arrives is let in and reported ready once`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val onA = a.join(steve)
        a.update(steve) { it.copy(coins = 8) }
        val system = clock()
        val arrive = AtomicReference<() -> Unit>()
        // Attaching reads the time once it found the profile missing, and then claims the wait for it.
        val clock = object : SculkClock by system {
            override fun monotonicNanos(): Long {
                if (Thread.currentThread().name == "join") arrive.getAndSet(null)?.invoke()
                return system.monotonicNanos()
            }
        }
        val b = server("b", profiles("b"), clock = clock) { Profile() }
        val ready = CopyOnWriteArrayList<Long>()
        b.onReady(handlers()) { _, profile -> ready += profile.coins }
        val login = b.claimLogin(steve).getOrThrow()
        arrive.set {
            a.quit(onA)
            while (b.find(steve) == null) Thread.sleep(5)
        }

        val joined = CompletableDeferred<Boolean>()
        Thread({ joined.complete(b.attach(Any(), steve) { failures += it }) }, "join").start()

        assertTrue(withTimeout(10.seconds) { joined.await() }, "the join was refused although the profile had arrived")
        delay(200.milliseconds)
        assertEquals(listOf(8L), ready)
        login.close()
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a joined player waiting on a server that died loads once its lease runs out`() = real {
        // A server that took the player and stopped, without renewing or letting go.
        val dead = PlayerLeases.open(profiles("dead"), PlayerHandoff("dead", lease = 3.seconds), port = 25565).getOrThrow()
        assertInstanceOf(Take.Taken::class.java, dead.take(steve).getOrThrow())
        val b = server("b", profiles("b"), loadTimeout = 6.seconds) { Profile() }

        val login = withTimeout(1.seconds) { b.claimLogin(steve).getOrThrow() }
        assertTrue(b.attach(Any(), steve) { failures += it })
        assertNull(b.find(steve))
        assertEquals(Profile(), withTimeout(8.seconds) { b.load(steve) }.getOrThrow())
        assertNotNull(b.find(steve))
        login.close()
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a login that ends before its join stops waiting and leaves the profile to the server that holds it`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val b = server("b", profiles("b")) { Profile() }
        val onA = a.join(steve)
        a.update(steve) { it.copy(coins = 7) }

        // Refused by another plugin's login gate, say, while a still holds the profile.
        b.claimLogin(steve).getOrThrow().close()
        delay(300.milliseconds)
        a.quit(onA)
        delay(1.seconds)
        assertNull(b.find(steve), "b did not take the profile for a login that ended")
        val c = server("c", profiles("c"), loadTimeout = 1.seconds) { Profile() }
        assertEquals(7, c.load(steve).getOrThrow().coins, "nobody holds the lease, so another server takes it at once")
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a server that lost its lease cannot save over the server that took the player`() = real {
        val a = server("a", profiles("a")) { Profile() }
        // b's clock is an hour ahead, as if a had stalled for that long without renewing.
        val b = server("b", profiles("b"), clock = clock(ahead = 1.hours)) { Profile() }
        val stale = a.join(steve)
        a.update(steve) { it.copy(coins = 1) }
        a.save(steve).getOrThrow()

        b.join(steve)
        assertEquals(1, b[steve].coins)
        b.update(steve) { it.copy(coins = 50) }
        b.save(steve).getOrThrow()

        a.update(steve) { it.copy(coins = 2) }
        val refused = assertInstanceOf(ProfileOwnedElsewhere::class.java, a.save(steve))
        assertEquals("b", refused.owner)
        assertEquals(50, profiles("check").load(steve).getOrThrow()?.coins)

        a.quit(stale)
        delay(500.milliseconds)
        assertEquals(50, profiles("check2").load(steve).getOrThrow()?.coins, "the quit of the stale copy writes nothing")
        assertTrue(failures.none { it is ProfilesNotSaved && it.kept }, failures.toString())
    }

    @Test
    fun `saveAll names the players another server took over, beside those whose save failed`() = real {
        val a = server("a", FailingStore(profiles("a"), alex)) { Profile() }
        val b = server("b", profiles("b"), clock = clock(ahead = 1.hours)) { Profile() }
        a.join(steve)
        a.update(steve) { it.copy(coins = 2) }
        b.join(steve)

        val taken = assertInstanceOf(ProfilesNotSaved::class.java, a.saveAll())
        assertEquals(listOf(steve), taken.players)
        assertFalse(taken.kept)
        assertFalse("stopping" in taken.describe(), taken.describe())
        a.join(alex)
        a.update(alex) { it.copy(coins = 3) }
        val both = assertInstanceOf(ProfilesNotSaved::class.java, a.saveAll())

        assertEquals(setOf(steve, alex), both.players.toSet())
        assertFalse(both.kept)
        assertTrue("$steve" in both.hint && "$alex" !in both.hint, both.hint)
        assertEquals(1, failures.count { it is ProfilesNotSaved && steve in it.players }, "the log names a lost profile once")
    }

    @Test
    fun `a stalled handoff message never costs another player's lease`() = real {
        val network = FakeNetwork(background)
        val stalled = object : Network by network.node("a") {
            override suspend fun <T : Any> broadcast(type: MessageType<T>, message: T): SculkResult<Unit> = awaitCancellation()
        }
        val failing = FailingStore(profiles("a"), steve)
        val a = server("a", failing, handoff = PlayerHandoff("a", lease = 3.seconds, network = stalled)) { Profile() }
        a.join(alex)
        val session = a.join(steve)
        a.update(steve) { it.copy(coins = 1) }
        // The quit save fails, so the next round saves and hands the profile over, message included.
        a.quit(session)
        delay(300.milliseconds)
        failing.player = null
        delay(5.seconds)

        assertEquals(1, profiles("check").load(steve).getOrThrow()?.coins)
        val b = PlayerLeases.open(profiles("b"), PlayerHandoff("b", lease = 3.seconds), port = 25565).getOrThrow()
        assertInstanceOf(Take.Taken::class.java, b.take(steve).getOrThrow())
        assertInstanceOf(Take.Held::class.java, b.take(alex).getOrThrow())
    }

    @Test
    fun `an offline load of a player on another server gives up after the load timeout`() = real {
        val a = server("a", profiles("a")) { Profile() }
        val b = server("b", profiles("b"), loadTimeout = 1.seconds) { Profile() }
        a.join(steve)

        val started = System.nanoTime()
        val refused = assertInstanceOf(SculkFailure.Timeout::class.java, b.load(steve))
        val tookMillis = (System.nanoTime() - started) / 1_000_000
        assertTrue(tookMillis in 900..3_000, "refused after $tookMillis ms")
        assertTrue("'a'" in refused.operation, refused.operation)
    }

    @Test
    fun `a server that restarts with the same id frees what its previous run held`() = real {
        val crashed = server("a", profiles("a")) { Profile() }
        crashed.join(steve)

        server("a", profiles("a-restarted")) { Profile() }
        val b = server("b", profiles("b"), loadTimeout = 1.seconds) { Profile() }
        b.claim(steve).getOrThrow()
    }

    @Test
    fun `the network message of a let-go profile wakes the waiting server before its next check`() = real {
        val network = FakeNetwork(background)
        val gate = CompletableDeferred<Unit>()
        val a = server("a", GatedStore(profiles("a"), gate), handoff = PlayerHandoff(network = network.node("a"))) { Profile() }
        val b = server(
            "b",
            profiles("b"),
            loadTimeout = 20.seconds,
            handoff = PlayerHandoff(network = network.node("b")),
            poll = 30.seconds,
        ) { Profile() }
        a.quit(a.join(steve).also { a.update(steve) { profile -> profile.copy(coins = 3) } })
        val joining = background.async { b.claim(steve) }
        // b checks 3.15 s and 6.35 s after it started; the release lands between them.
        delay(3_500.milliseconds)
        val released = System.nanoTime()
        gate.complete(Unit)
        joining.await().getOrThrow()
        val tookMillis = (System.nanoTime() - released) / 1_000_000
        assertTrue(tookMillis < 1_500, "woke $tookMillis ms after the release")
        assertEquals(3, b[steve].coins)
    }

    @Test
    fun `increments from another server survive the owner's later save and show in its live copy`() = real {
        val votesOnA = PlayerCounter("votes", Voter::votes) { voter, votes -> voter.copy(votes = votes) }
        val votesOnB = PlayerCounter("votes", Voter::votes) { voter, votes -> voter.copy(votes = votes) }
        val databaseA = database("a")
        val databaseB = database("b")
        val votersA = databaseA.repository<Voter, String>("voters").getOrThrow()
        val votersB = databaseB.repository<Voter, String>("voters").getOrThrow()
        val storeA = PlayerStore.rows(databaseA, votersA, UUID::toString, Voter::uuid, listOf(votesOnA))
        val storeB = PlayerStore.rows(databaseB, votersB, UUID::toString, Voter::uuid, listOf(votesOnB))
        val a = server("a", storeA) { Voter(it.toString()) }
        val b = server("b", storeB) { Voter(it.toString()) }
        a.join(steve)
        a.update(steve) { it.copy(votes = it.votes + 2, title = "voter") }

        listOf(
            background.async { repeat(20) { b.increment(steve, votesOnB, 1).getOrThrow() } },
            background.async { repeat(20) { a.increment(steve, votesOnA, 1).getOrThrow() } },
            background.async {
                repeat(5) {
                    a.update(steve) { it.copy(votes = it.votes + 1) }
                    a.save(steve).getOrThrow()
                }
            },
        ).awaitAll()
        a.save(steve).getOrThrow()

        assertEquals(Voter(steve.toString(), votes = 47, title = "voter"), storeB.load(steve).getOrThrow())
        a.update(steve) { it }
        a.save(steve).getOrThrow()
        assertEquals(47, a[steve].votes)
        // An offline player's first increment stores their default with it added.
        b.increment(alex, votesOnB, 4).getOrThrow()
        assertEquals(Voter(alex.toString(), votes = 4), storeA.load(alex).getOrThrow())
    }

    /** A store whose saves of [player] fail. */
    private class FailingStore<T : Any>(private val inner: PlayerStore<T>, @Volatile var player: UUID?) :
        PlayerStore<T> by inner,
        SqlBacked by (inner as SqlBacked) {
        override suspend fun save(playerId: UUID, profile: T): SculkResult<Unit> {
            if (playerId == player) return SculkFailure.OperationFailed("save", IllegalStateException("disk full"))
            return inner.save(playerId, profile)
        }
    }

    /** A store whose saves wait for [gate], to hold a quit save in flight. */
    private class GatedStore<T : Any>(
        private val inner: PlayerStore<T>,
        private val gate: CompletableDeferred<Unit>,
        private val saving: CompletableDeferred<Unit> = CompletableDeferred(),
    ) : PlayerStore<T> by inner,
        SqlBacked by (inner as SqlBacked) {
        override suspend fun save(playerId: UUID, profile: T): SculkResult<Unit> {
            saving.complete(Unit)
            gate.await()
            return inner.save(playerId, profile)
        }
    }
}
