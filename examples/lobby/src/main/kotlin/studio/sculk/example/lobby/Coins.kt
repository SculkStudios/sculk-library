package studio.sculk.example.lobby

import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.flatMap
import studio.sculk.leaderboard.Leaderboard
import studio.sculk.map
import studio.sculk.onFailure
import studio.sculk.onSuccess
import studio.sculk.playerdata.PlayerData
import studio.sculk.votifier.Vote
import studio.sculk.votifier.Votes
import java.util.UUID

/**
 * Coins live in each player's [profiles] and are ranked on [board]. A change goes through the profile
 * first, so the board only ever shows a balance that was stored.
 */
class Coins(private val profiles: PlayerData<Profile>, val board: Leaderboard<UUID>) {
    /** [player]'s coins, online or not; a player who never joined has none. */
    suspend fun balance(player: UUID): SculkResult<Long> = profiles.load(player).map { it.coins }

    /** Pays [player], online or not, for one vote, and returns their new profile once it is saved. */
    suspend fun payVote(player: UUID, amount: Long): SculkResult<Profile> =
        profiles.edit(player) { it.copy(coins = it.coins + amount, votes = it.votes + 1) }
            .flatMap { profile -> board.record(player, profile.coins.toDouble()).map { profile } }
}

/**
 * Pays every vote whose voter the server knows; a name it has never seen earns nothing, since there is
 * no profile to pay. [thank] runs once the coins are stored, and a failed save goes to the scope's failures.
 */
fun payVotes(votes: Votes, coins: Coins, reward: () -> Int, thank: (Vote, Profile) -> Unit): SculkHandle = votes.observe { vote ->
    val voter = vote.uniqueId ?: return@observe
    coins.payVote(voter, reward().toLong())
        .onSuccess { profile -> thank(vote, profile) }
        .onFailure(votes.scope.failures::report)
}
