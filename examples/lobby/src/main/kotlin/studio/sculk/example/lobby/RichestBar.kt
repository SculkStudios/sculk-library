package studio.sculk.example.lobby

import studio.sculk.leaderboard.LeaderboardSnapshot
import studio.sculk.presentation.BossBars
import studio.sculk.presentation.SharedBossBar
import java.util.UUID

/**
 * One boss bar every player shares, naming the richest player. It is one bar whatever the number of
 * viewers, retitled only when the coins board refreshes.
 */
fun richestBar(bars: BossBars, coins: Coins, template: () -> String): SharedBossBar {
    val bar = bars.show(template(), values = leaderOf(coins.board.snapshot))
    coins.board.onRefresh { snapshot -> bar.title(template(), leaderOf(snapshot)) }
    return bar
}

private fun leaderOf(snapshot: LeaderboardSnapshot<UUID>): Map<String, Any?> {
    val first = snapshot.entry(1)
    return mapOf(
        "name" to (first?.let(snapshot::nameOf) ?: "nobody yet"),
        "coins" to (first?.score?.toLong() ?: 0L),
    )
}
