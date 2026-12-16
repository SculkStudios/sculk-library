package studio.sculk.leaderboard

import studio.sculk.SculkResult

/** A member's [position], counted from zero, for the [score] it was counted from. */
internal class RankedScore(val position: Long, val score: Double)

/** A store that reads a member's score and the position it ranks at in one call, so the two belong together. */
internal interface ScoreLookup {
    /** [member]'s score and its position by [order] and [ties], or null when it has no score. */
    suspend fun ranked(board: String, period: String, member: String, order: ScoreOrder, ties: TieOrder): SculkResult<RankedScore?>
}
