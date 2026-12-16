package studio.sculk.playerdata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.playerdata.testing.FakePlayerStore
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class CounterTest {
    private val coins = PlayerCounter("coins", Profile::coins) { profile, coins -> profile.copy(coins = coins) }

    @Test
    fun `an increment of a player online here changes the live copy and the store at once`() = harness {
        val store = FakePlayerStore(listOf(coins))
        store.put(steve, Profile(coins = 10))
        val profiles = FakePlayerData(scope, store, Harness.SETTINGS, failures::add, work, clock) { Profile() }
        profiles.join(steve).getOrThrow()

        profiles.increment(steve, coins, 5).getOrThrow()

        assertEquals(15, profiles[steve].coins)
        assertEquals(15, store.saved(steve)?.coins)
        profiles.quit(steve)
        test.testScheduler.runCurrent()
        assertEquals(15, store.saved(steve)?.coins, "the quit save does not add the increment a second time")
    }

    @Test
    fun `increments made elsewhere survive the next save of the live copy and then show in it`() = harness {
        val store = FakePlayerStore(listOf(coins))
        store.put(steve, Profile(coins = 10))
        val profiles = FakePlayerData(scope, store, Harness.SETTINGS, failures::add, work, clock) { Profile() }
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = it.coins - 4, stats = mapOf("kills" to 1)) }

        // Another server adds in the store while this one holds an older copy.
        store.add(steve, coins, 100).getOrThrow()
        profiles.save(steve).getOrThrow()

        assertEquals(Profile(coins = 106, stats = mapOf("kills" to 1)), store.saved(steve))
        assertEquals(106, profiles[steve].coins)
        profiles.update(steve) { it.copy(coins = it.coins + 1) }
        profiles.save(steve).getOrThrow()
        assertEquals(107, store.saved(steve)?.coins)
    }

    @Test
    fun `an increment of a player with no stored profile stores the default with it added`() = harness {
        val store = FakePlayerStore(listOf(coins))
        val profiles = FakePlayerData(scope, store, Harness.SETTINGS, failures::add, work, clock) { Profile(coins = 1) }

        profiles.increment(steve, coins, 2).getOrThrow()
        profiles.increment(steve, coins, 3).getOrThrow()

        assertEquals(Profile(coins = 6), store.saved(steve))
    }

    @Test
    fun `an increment stored while the data closes is not taken back by the last save`() = harness {
        val inner = FakePlayerStore(listOf(coins))
        inner.put(steve, Profile(coins = 10))
        val added = CountDownLatch(1)
        val gate = CompletableDeferred<Unit>()
        val store = object : PlayerStore<Profile> by inner, CountingStore<Profile> by inner {
            override suspend fun add(playerId: UUID, counter: PlayerCounter<Profile>, by: Long): SculkResult<Boolean> =
                inner.add(playerId, counter, by).also {
                    added.countDown()
                    gate.await()
                }
        }
        val profiles = FakePlayerData(scope, store, Harness.SETTINGS, failures::add, Dispatchers.IO, clock) { Profile() }
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = it.coins + 1) }

        val incrementing = test.async(Dispatchers.IO) { profiles.increment(steve, coins, 5) }
        assertTrue(added.await(5, TimeUnit.SECONDS))
        val closing = thread { profiles.close() }
        // It waits with a timeout only for its last save, which needs the increment to end first.
        assertTimeoutPreemptively(Duration.ofSeconds(5)) { while (closing.state != Thread.State.TIMED_WAITING) Thread.onSpinWait() }
        gate.complete(Unit)
        closing.join()

        incrementing.await().getOrThrow()
        assertEquals(16, inner.saved(steve)?.coins)
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a counter saved while the save's caller is cancelled is not added again by the next save`() = harness {
        val inner = FakePlayerStore(listOf(coins))
        inner.put(steve, Profile(coins = 10))
        val gate = CompletableDeferred<Unit>()
        val store = object : PlayerStore<Profile> by inner, CountingStore<Profile> by inner {
            // As a database does: once it commits, no cancelled caller keeps the answer from coming back.
            override suspend fun saveCounted(playerId: UUID, profile: Profile, base: Profile): SculkResult<Profile> =
                withContext(NonCancellable) { inner.saveCounted(playerId, profile, base).also { gate.await() } }
        }
        val profiles = FakePlayerData(scope, store, Harness.SETTINGS, failures::add, work, clock) { Profile() }
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = it.coins + 1) }

        val saving = test.async { profiles.save(steve) }
        test.testScheduler.runCurrent()
        assertEquals(11, inner.saved(steve)?.coins)
        saving.cancel()
        gate.complete(Unit)
        test.testScheduler.runCurrent()
        assertTrue(saving.isCancelled)

        profiles.close()
        assertEquals(11, inner.saved(steve)?.coins)
        assertEquals(1, inner.saves)
    }

    @Test
    fun `a store whose counters cannot be read after a save ends no round of saves`() = harness {
        val inner = FakePlayerStore(listOf(coins))
        val store = object : PlayerStore<Profile> by inner, CountingStore<Profile> by inner {
            override val counters: List<PlayerCounter<Profile>>
                get() = if (inner.saves == 0) inner.counters else throw CancellationException("the store is gone")
        }
        val profiles = FakePlayerData(scope, store, PlayerDataSettings("test", savesAtOnce = 1), failures::add, work, clock) { Profile() }
        for (player in listOf(steve, alex)) {
            profiles.join(player).getOrThrow()
            profiles.update(player) { it.copy(coins = it.coins + 1) }
        }
        profiles.saveAll().getOrThrow()
        assertEquals(listOf(1L, 1L), listOf(inner.saved(steve)?.coins, inner.saved(alex)?.coins))
    }

    @Test
    fun `a store whose counters can be read only once opens and counts`() = harness {
        val inner = FakePlayerStore(listOf(coins))
        var reads = 0
        val store = object : PlayerStore<Profile> by inner, CountingStore<Profile> by inner {
            override val counters: List<PlayerCounter<Profile>>
                get() = if (reads++ == 0) inner.counters else error("the store is gone")
        }
        val profiles = FakePlayerData(scope, store, Harness.SETTINGS, failures::add, work, clock) { Profile() }
        profiles.increment(steve, coins, 5).getOrThrow()
        assertEquals(5, inner.saved(steve)?.coins)
    }

    /** A counter that fails on a profile with [BROKEN] in its stats while [fails]; with [marking], every profile it changes is one. */
    private class Fragile(marking: Boolean) {
        @Volatile var fails = true

        val coins = PlayerCounter<Profile>(
            "coins",
            { profile ->
                check(!fails || BROKEN !in profile.stats) { "this counter cannot read that profile" }
                profile.coins
            },
            { profile, coins -> profile.copy(coins = coins, stats = if (marking) profile.stats + (BROKEN to 1) else profile.stats) },
        )
    }

    /** Steve, whose counter another server raised by 100 and who spent 4 here, and Alex, who earned 1. */
    private suspend fun Harness.raisedElsewhere(store: FakePlayerStore<Profile>): FakePlayerData<Profile> {
        store.put(steve, Profile(coins = 10))
        val settings = PlayerDataSettings("test", savesAtOnce = 1)
        val profiles = FakePlayerData(scope, store, settings, failures::add, work, clock) { Profile() }
        profiles.join(steve).getOrThrow()
        profiles.join(alex).getOrThrow()
        store.put(steve, Profile(coins = 110))
        profiles.update(steve) { it.copy(coins = it.coins - 4) }
        profiles.update(alex) { it.copy(coins = it.coins + 1) }
        return profiles
    }

    @Test
    fun `a counter that throws after its change was stored fails no save and that change is written once`() = harness {
        val fragile = Fragile(marking = true)
        val store = FakePlayerStore(listOf(fragile.coins))
        val profiles = raisedElsewhere(store)

        profiles.saveAll().getOrThrow()

        assertEquals(listOf(106L, 1L), listOf(store.saved(steve)?.coins, store.saved(alex)?.coins))
        val reported = assertInstanceOf(SculkFailure.OperationFailed::class.java, failures.single())
        assertEquals("this counter cannot read that profile", reported.cause.message)
        assertEquals(6, profiles[steve].coins, "the live copy stays as it was")

        fragile.fails = false
        profiles.update(steve) { it.copy(coins = it.coins + 1) }
        profiles.save(steve).getOrThrow()
        assertEquals(107, store.saved(steve)?.coins)
        assertEquals(107, profiles[steve].coins, "the next save takes in what the last one could not")
    }

    @Test
    fun `a counter that throws after its change was stored does not keep closing from saving the others`() = harness {
        val store = FakePlayerStore(listOf(Fragile(marking = true).coins))
        raisedElsewhere(store).close()
        assertEquals(listOf(106L, 1L), listOf(store.saved(steve)?.coins, store.saved(alex)?.coins))
        assertInstanceOf(SculkFailure.OperationFailed::class.java, failures.single())
    }

    @Test
    fun `an increment whose live copy cannot take it in is stored once and shows after the next save`() = harness {
        val fragile = Fragile(marking = false)
        val store = FakePlayerStore(listOf(fragile.coins))
        store.put(steve, Profile(coins = 10))
        val profiles = FakePlayerData(scope, store, Harness.SETTINGS, failures::add, work, clock) { Profile() }
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(stats = mapOf(BROKEN to 1)) }

        profiles.increment(steve, fragile.coins, 5).getOrThrow()
        assertEquals(15, store.saved(steve)?.coins)
        assertInstanceOf(SculkFailure.OperationFailed::class.java, failures.single())

        fragile.fails = false
        profiles.save(steve).getOrThrow()
        assertEquals(15, store.saved(steve)?.coins)
        assertEquals(15, profiles[steve].coins)
    }

    @Test
    fun `an increment of a counter the store does not keep is refused as a programming error`() = harness {
        val profiles = FakePlayerData(scope, FakePlayerStore(), Harness.SETTINGS, failures::add, work, clock) { Profile() }
        val refused = try {
            profiles.increment(steve, coins, 1)
            null
        } catch (expected: IllegalArgumentException) {
            expected
        }
        assertNotNull(refused)
    }

    private companion object {
        const val BROKEN = "broken"
    }
}
