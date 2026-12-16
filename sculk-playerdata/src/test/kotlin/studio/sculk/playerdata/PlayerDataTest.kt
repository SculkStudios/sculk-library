@file:OptIn(ExperimentalCoroutinesApi::class)

package studio.sculk.playerdata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import studio.sculk.playerdata.testing.FakePlayerData
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PlayerDataTest {
    @Test
    fun `a player with no saved profile joins with the default and nothing is saved until it changes`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        assertEquals(Profile(), profiles[steve])
        profiles.quit(steve)
        test.testScheduler.advanceTimeBy(10.minutes)
        assertEquals(0, store.saves)
        assertNull(store.saved(steve))
    }

    @Test
    fun `a player joins with their saved profile and an update is saved when they quit`() = harness {
        store.put(steve, Profile(coins = 40))
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        assertEquals(40, profiles[steve].coins)
        assertEquals(50, profiles.update(steve) { it.copy(coins = it.coins + 10) }.coins)
        profiles.quit(steve)
        test.testScheduler.runCurrent()
        assertEquals(Profile(coins = 50), store.saved(steve))
    }

    @Test
    fun `changed profiles are saved at every autosave while their players play`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.join(alex).getOrThrow()
        profiles.update(steve) { it.copy(coins = 1) }
        test.testScheduler.advanceTimeBy(5.minutes + 1.seconds)
        assertEquals(1, store.saved(steve)?.coins)
        assertNull(store.saved(alex), "an unchanged profile is not written")
        profiles.update(steve) { it.copy(coins = 2) }
        test.testScheduler.advanceTimeBy(5.minutes)
        assertEquals(2, store.saved(steve)?.coins)
        assertEquals(2, store.saves)
    }

    @Test
    fun `a load that fails refuses the join, keeps nothing in memory and the next join loads again`() = harness {
        val profiles = profiles()
        store.failLoads = SculkFailure.Timeout("the database", 1.seconds)
        assertInstanceOf(SculkFailure.Timeout::class.java, profiles.join(steve))
        assertNull(profiles.find(steve))
        assertTrue(profiles.players.isEmpty())
        store.failLoads = null
        profiles.join(steve).getOrThrow()
        assertEquals(2, store.loads)
    }

    @Test
    fun `a load past the timeout refuses the join rather than letting the player in on the default`() = harness {
        val profiles = profiles(Harness.SETTINGS.copy(loadTimeout = 2.seconds))
        val held = store.holdLoads()
        val joined = test.async { profiles.join(steve) }
        test.testScheduler.advanceTimeBy(3.seconds)
        assertInstanceOf(SculkFailure.Timeout::class.java, joined.await())
        assertNull(profiles.find(steve))
        held.close()
    }

    @Test
    fun `logins of one player at once share a single load`() = harness {
        val sessions = sessions()
        val held = store.holdLoads()
        val claims = List(5) { test.async { sessions.claim(steve) } }
        test.testScheduler.runCurrent()
        held.close()
        claims.awaitAll().forEach { it.getOrThrow() }
        assertEquals(1, store.loads)
        sessions.close()
    }

    @Test
    fun `a rejoin during the quit save gets the newest copy without reading the store, and that save lands`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = 5) }
        val held = store.holdSaves()
        profiles.quit(steve)
        test.testScheduler.runCurrent()
        assertEquals(1, store.saves, "the quit save is in flight")

        profiles.join(steve).getOrThrow()
        assertEquals(1, store.loads, "the rejoin used the copy in memory")
        assertEquals(5, profiles[steve].coins)
        profiles.update(steve) { it.copy(coins = 7) }
        held.close()
        test.testScheduler.runCurrent()
        assertEquals(5, store.saved(steve)?.coins)

        profiles.quit(steve)
        test.testScheduler.runCurrent()
        assertEquals(7, store.saved(steve)?.coins)
    }

    @Test
    fun `a change made while the quit save runs is saved right after it rather than at the next autosave`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = 5) }
        val held = store.holdSaves()
        profiles.quit(steve)
        test.testScheduler.runCurrent()
        assertEquals(1, store.saves, "the quit save is in flight")

        profiles.update(steve) { it.copy(coins = 7) }
        held.close()
        test.testScheduler.runCurrent()
        assertEquals(7, store.saved(steve)?.coins)
        assertEquals(2, store.saves)
    }

    @Test
    fun `saves of one player never overlap and the value stored last is the newest`() = harness {
        val recording = RecordingStore()
        val profiles = FakePlayerData(scope, recording, Harness.SETTINGS, failures::add, work, clock) {
            Profile()
        }
        profiles.join(steve).getOrThrow()
        for (coins in 1L..20L) {
            profiles.update(steve) { it.copy(coins = coins) }
            test.launch { profiles.save(steve) }
            // Each save takes 10 ms, so later changes arrive while earlier saves still run.
            test.testScheduler.advanceTimeBy(3.milliseconds)
        }
        profiles.quit(steve)
        test.testScheduler.advanceTimeBy(1.seconds)
        assertEquals(1, recording.mostAtOnce)
        assertEquals(20, recording.stored[steve]?.coins)
        assertEquals(recording.written.sortedBy { it.coins }, recording.written, "every save wrote a newer value than the one before")
    }

    @Test
    fun `updates racing on many threads lose no change`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        withContext(Dispatchers.Default) {
            List(8) {
                async {
                    repeat(1_000) { profiles.update(steve) { it.copy(coins = it.coins + 1) } }
                }
            }.awaitAll()
        }
        assertEquals(8_000, profiles[steve].coins)
    }

    @Test
    fun `a saved profile stays in memory for unloadAfter after its player left and is then unloaded`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = 3) }
        profiles.quit(steve)
        test.testScheduler.advanceTimeBy(30.seconds)
        assertEquals(3, profiles.find(steve)?.coins)
        test.testScheduler.advanceTimeBy(1.minutes)
        assertNull(profiles.find(steve))
        val failure = assertThrows<IllegalStateException> { profiles[steve] }
        assertTrue(failure.message.orEmpty().contains("load or edit"), failure.message)
        assertThrows<IllegalStateException> { profiles.update(steve) { it } }
        assertEquals(3, profiles.load(steve).getOrThrow().coins)
        assertEquals(2, store.loads)
    }

    @Test
    fun `a profile whose save failed is kept, never unloaded and saved at the next autosave`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = 9) }
        store.failSaves = SculkFailure.Timeout("the database", 1.seconds)
        profiles.quit(steve)
        test.testScheduler.advanceTimeBy(3.minutes)
        assertEquals(9, profiles.find(steve)?.coins, "unsaved changes are never dropped")
        val reported = assertInstanceOf(ProfilesNotSaved::class.java, failures.first())
        assertEquals(listOf(steve), reported.players)
        assertTrue(reported.kept)

        store.failSaves = null
        test.testScheduler.advanceTimeBy(3.minutes)
        assertEquals(9, store.saved(steve)?.coins)
        test.testScheduler.advanceTimeBy(2.minutes)
        assertNull(profiles.find(steve), "once saved it unloads")
    }

    @Test
    fun `edit of an offline player loads, changes and saves before returning, and a login meanwhile sees the change`() = harness {
        store.put(steve, Profile(coins = 1))
        val profiles = profiles()
        val held = store.holdLoads()
        val edited = test.async { profiles.edit(steve) { it.copy(coins = it.coins + 100) } }
        val joined = test.async { profiles.join(steve) }
        test.testScheduler.runCurrent()
        held.close()
        assertEquals(101, edited.await().getOrThrow().coins)
        joined.await().getOrThrow()
        assertEquals(101, store.saved(steve)?.coins)
        assertEquals(101, profiles[steve].coins)
        assertEquals(1, store.loads)
    }

    @Test
    fun `edit of an online player changes the live copy and saves it`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.edit(steve) { it.copy(stats = mapOf("kills" to 2)) }.getOrThrow()
        assertEquals(mapOf("kills" to 2), profiles[steve].stats)
        assertEquals(mapOf("kills" to 2), store.saved(steve)?.stats)
    }

    @Test
    fun `edit returns the failure when the save fails, and the change waits in memory for the next save`() = harness {
        val profiles = profiles()
        store.failSaves = SculkFailure.Timeout("the database", 1.seconds)
        assertInstanceOf(SculkFailure.Timeout::class.java, profiles.edit(alex) { it.copy(coins = 4) })
        assertEquals(4, profiles.find(alex)?.coins)
        store.failSaves = null
        profiles.saveAll().getOrThrow()
        assertEquals(4, store.saved(alex)?.coins)
    }

    @Test
    fun `load of an offline player reads the store or gives the default and writes nothing`() = harness {
        store.put(steve, Profile(coins = 12))
        val profiles = profiles()
        assertEquals(12, profiles.load(steve).getOrThrow().coins)
        assertEquals(Profile(), profiles.load(alex).getOrThrow())
        test.testScheduler.advanceTimeBy(10.minutes)
        assertEquals(0, store.saves)
    }

    @Test
    fun `a corrupt or unreadable profile fails the join rather than replacing it with the default`() = harness {
        val profiles = profiles()
        store.failLoads = SculkFailure.InvalidInput("Profile", "a saved profile", "{ broken")
        assertInstanceOf(SculkFailure.InvalidInput::class.java, profiles.join(steve))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, profiles.edit(steve) { it.copy(coins = 1) })
        assertEquals(0, store.saves)
    }

    @Test
    fun `saveAll names every player whose profile could not be saved`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.join(alex).getOrThrow()
        profiles.update(steve) { it.copy(coins = 1) }
        profiles.update(alex) { it.copy(coins = 1) }
        store.failSaves = SculkFailure.Timeout("the database", 1.seconds)
        val failure = assertInstanceOf(ProfilesNotSaved::class.java, profiles.saveAll())
        assertEquals(setOf(steve, alex), failure.players.toSet())
        assertInstanceOf(SculkFailure.Timeout::class.java, failure.reason)
    }

    @Test
    fun `a second login of a player still online keeps the profile through the first session's quit`() = harness {
        val sessions = sessions()
        val first = Any()
        val second = Any()
        val firstLogin = sessions.claim(steve).getOrThrow()
        assertTrue(sessions.attach(first, steve))
        sessions.update(steve) { it.copy(coins = 8) }

        // The same player logs in again while the first connection is still open; the old session quits
        // and its login is released before the new one joins, which may take longer than unloadAfter.
        val secondLogin = sessions.claim(steve).getOrThrow()
        sessions.detach(first)
        firstLogin.close()
        test.testScheduler.advanceTimeBy(10.minutes)

        assertTrue(sessions.attach(second, steve), "the new login holds the profile until its session joins")
        assertEquals(8, sessions[steve].coins)
        assertEquals(1, store.loads)
        test.testScheduler.advanceTimeBy(10.minutes)
        assertEquals(8, sessions.find(steve)?.coins, "held by the second session, it is never unloaded")
        sessions.detach(second)
        secondLogin.close()
        sessions.close()
    }

    @Test
    fun `a join with no profile in memory is refused so the binding disconnects the player`() = harness {
        val sessions = sessions()
        assertFalse(sessions.attach(Any(), steve))
        sessions.close()
    }

    @Test
    fun `players already online are adopted, unless they left while their profile loaded`() = harness {
        val sessions = sessions()
        val stays = Any()
        val leaves = Any()
        val held = store.holdLoads()
        val adopted = test.async { sessions.adopt(stays, steve) { true } }
        val gone = test.async { sessions.adopt(leaves, alex) { true } }
        test.testScheduler.runCurrent()
        sessions.detach(leaves)
        held.close()
        adopted.await().getOrThrow()
        gone.await().getOrThrow()
        test.testScheduler.advanceTimeBy(5.minutes)
        assertNotNull(sessions.find(steve))
        assertNull(sessions.find(alex), "the player who left was not held")
        sessions.close()
    }

    @Test
    fun `closing saves every changed profile and refuses calls afterwards`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = 21) }
        scope.close()
        assertEquals(21, store.saved(steve)?.coins)
        assertTrue(profiles.isClosed)
        assertNull(profiles.find(steve))
        assertThrows<IllegalStateException> { profiles[steve] }
        assertInstanceOf(SculkFailure.Closed::class.java, profiles.load(steve))
        assertInstanceOf(SculkFailure.Closed::class.java, profiles.join(alex))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `closing gives up after closeTimeout and reports the players whose changes were lost`() = harness {
        val profiles = profiles(Harness.SETTINGS.copy(closeTimeout = 200.milliseconds))
        profiles.join(steve).getOrThrow()
        profiles.update(steve) { it.copy(coins = 1) }
        val held = store.holdSaves()
        profiles.close()
        held.close()
        val lost = assertInstanceOf(ProfilesNotSaved::class.java, failures.single())
        assertFalse(lost.kept)
        assertEquals(listOf(steve), lost.players)
        assertInstanceOf(SculkFailure.Timeout::class.java, lost.reason)
    }

    @Test
    fun `closing with nothing changed does not wait for the store`() = harness {
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        val held = store.holdSaves()
        val started = System.nanoTime()
        profiles.close()
        assertTrue(System.nanoTime() - started < 1_000_000_000L)
        held.close()
        assertEquals(0, store.saves)
    }

    @Test
    fun `settings refuse a blank name and durations that are not positive and finite`() {
        assertThrows<IllegalArgumentException> { PlayerDataSettings(" ") }
        assertThrows<IllegalArgumentException> { PlayerDataSettings("coins", loadTimeout = Duration.ZERO) }
        assertThrows<IllegalArgumentException> { PlayerDataSettings("coins", autosaveEvery = Duration.INFINITE) }
        assertThrows<IllegalArgumentException> { PlayerDataSettings("coins", unloadAfter = (-1).seconds) }
    }
}

private fun PlayerDataSettings.copy(loadTimeout: Duration = this.loadTimeout, closeTimeout: Duration = this.closeTimeout) =
    PlayerDataSettings(name, loadTimeout, kickMessage, autosaveEvery, unloadAfter, closeTimeout)

private class RecordingStore : PlayerStore<Profile> {
    val stored = ConcurrentHashMap<UUID, Profile>()
    val written = CopyOnWriteArrayList<Profile>()
    private val running = AtomicInteger()

    @Volatile var mostAtOnce = 0

    override suspend fun load(playerId: UUID): SculkResult<Profile?> = SculkResult.success(stored[playerId])

    override suspend fun save(playerId: UUID, profile: Profile): SculkResult<Unit> {
        val now = running.incrementAndGet()
        mostAtOnce = maxOf(mostAtOnce, now)
        delay(10)
        stored[playerId] = profile
        written += profile
        running.decrementAndGet()
        return SculkResult.ok()
    }
}
