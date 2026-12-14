package studio.sculk.leaderboard

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.Database

/** One member's score as a store holds it. */
@SculkExperimental
public data class StoredScore(public val member: String, public val score: Double)

/**
 * Where boards keep their scores: [memory] in this process, [sql] in a database, or Valkey with
 * `sculk-leaderboards-valkey`. A [Leaderboard] calls it; a plugin chooses one and rarely calls it directly.
 *
 * Every board period is a separate set of `member` to `score`. Members within a set are ordered by
 * score, ties by member, and [ScoreOrder] says which end is first: for [ScoreOrder.HIGHEST_FIRST] both
 * descend, for [ScoreOrder.LOWEST_FIRST] both ascend, which is how Valkey's sorted sets order them. A
 * position is counted from zero. Every member is thread-safe; a failure says what the backend refused.
 */
@SculkExperimental
public interface LeaderboardStore {
    /** Sets [member]'s score to [score]. */
    public suspend fun set(board: String, period: String, member: String, score: Double): SculkResult<Unit>

    /** Sets [member]'s score to [score] if it ranks better by [order] than the one held, and returns the score now held. */
    public suspend fun best(board: String, period: String, member: String, score: Double, order: ScoreOrder): SculkResult<Double>

    /** Adds [delta] to [member]'s score, from zero for a new member, and returns the new score. */
    public suspend fun add(board: String, period: String, member: String, delta: Double): SculkResult<Double>

    /** [member]'s score, or null when it has none. */
    public suspend fun score(board: String, period: String, member: String): SculkResult<Double?>

    /** [member]'s position by [order], from zero, or null when it has no score. */
    public suspend fun position(board: String, period: String, member: String, order: ScoreOrder): SculkResult<Long?>

    /** Up to [count] scores by [order] from [offset], counted from zero. */
    public suspend fun range(board: String, period: String, order: ScoreOrder, offset: Long, count: Int): SculkResult<List<StoredScore>>

    /** How many members have a score. */
    public suspend fun size(board: String, period: String): SculkResult<Long>

    /** Removes [member]'s score; true when it had one. */
    public suspend fun remove(board: String, period: String, member: String): SculkResult<Boolean>

    /** Removes every score of [period]. */
    public suspend fun clear(board: String, period: String): SculkResult<Unit>

    /** Removes every period of [board] whose id sorts before [period], as older periods' ids do. */
    public suspend fun clearBefore(board: String, period: String): SculkResult<Unit>

    @SculkExperimental
    public companion object {
        /** Scores in this process's memory, lost when it stops: for minigame rounds and tests. */
        public fun memory(): LeaderboardStore = MemoryLeaderboardStore()

        /**
         * Scores in [table] of [database], created with its indexes when missing, on SQLite, MySQL,
         * MariaDB or PostgreSQL. A rank is one indexed count, the first entries one indexed range read.
         * Fails with the database's failure when the table cannot be created, and with
         * [studio.sculk.SculkFailure.UnsupportedCapability] on another engine. Throws
         * [IllegalArgumentException] when [table] is not a lower-case SQL identifier.
         */
        public suspend fun sql(database: Database, table: String = "sculk_leaderboards"): SculkResult<LeaderboardStore> =
            SqlLeaderboardStore.open(database, table)
    }
}
