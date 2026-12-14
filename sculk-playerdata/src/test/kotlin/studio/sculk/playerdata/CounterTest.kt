package studio.sculk.playerdata

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import studio.sculk.getOrThrow
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.playerdata.testing.FakePlayerStore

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
}
