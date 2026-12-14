package studio.sculk.leaderboard.testing

import studio.sculk.FailureReporter
import studio.sculk.SculkFailureException
import studio.sculk.annotation.SculkExperimental
import studio.sculk.leaderboard.Leaderboard
import studio.sculk.leaderboard.LeaderboardKey
import studio.sculk.leaderboard.LeaderboardSettings
import studio.sculk.leaderboard.LeaderboardStore
import studio.sculk.leaderboard.StoreBackedLeaderboard
import studio.sculk.time.SculkClock

/**
 * A [Leaderboard] in memory with no scope, for tests of code that records and reads scores. It ranks,
 * pages and rolls periods over by [clock] exactly as a real board over [LeaderboardStore.memory] does,
 * but it never refreshes on a schedule: its snapshot changes only when the test calls `refresh()`. A
 * listener that throws fails that `refresh()`.
 */
@SculkExperimental
public class FakeLeaderboard<K : Any>(
    settings: LeaderboardSettings,
    keys: LeaderboardKey<K>,
    names: (suspend (K) -> String?)? = null,
    clock: SculkClock = SculkClock.SYSTEM,
) : Leaderboard<K> by StoreBackedLeaderboard(null, settings, LeaderboardStore.memory(), keys, names, clock, THROWING) {
    private companion object {
        val THROWING = FailureReporter { failure -> throw SculkFailureException(failure) }
    }
}
