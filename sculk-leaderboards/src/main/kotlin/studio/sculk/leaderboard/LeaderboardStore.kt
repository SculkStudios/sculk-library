package studio.sculk.leaderboard

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.Database
import java.time.Instant

/**
 * One member's score as a store holds it, and its display [name] when the store reads one with the score,
 * as [LeaderboardStore.query] with a name column does; null otherwise. [reachedAt] is when the member
 * reached the score, from a store that keeps it and a range read that ranks equal scores by time; null
 * otherwise.
 */
@SculkExperimental
public data class StoredScore(
    public val member: String,
    public val score: Double,
    public val name: String? = null,
    public val reachedAt: Instant? = null,
)

/**
 * Where boards keep their scores: [memory] in this process, [sql] in a database, Valkey with
 * `sculk-leaderboards-valkey`, or [query] over a table the plugin already keeps. A [Leaderboard] calls
 * it; a plugin chooses one and rarely calls it directly.
 *
 * Every board period is a separate set of `member` to `score`. Members within a set are ordered by
 * score, equal scores by [TieOrder], then by member, and [ScoreOrder] says which end is first: for
 * [ScoreOrder.HIGHEST_FIRST] scores and members descend and for [ScoreOrder.LOWEST_FIRST] they ascend,
 * which is how Valkey's sorted sets order them. A store that
 * keeps when each score changed, as [memory] and [sql] do, ranks it by the order it was written with,
 * so a board whose order changes ranks old ties the new way once they are written again; [query] reads
 * the plugin's own times by the order it is asked for. A position is counted from zero. Every member
 * is thread-safe; a failure says what the backend refused.
 */
@SculkExperimental
public interface LeaderboardStore {
    /** Sets [member]'s score to [score] at [at]. */
    public suspend fun set(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Unit>

    /** Sets [member]'s score to [score] at [at] if it ranks better by [order] than the one held, and returns the score now held. */
    public suspend fun best(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double>

    /** Adds [delta] to [member]'s score at [at], from zero for a new member, and returns the new score. */
    public suspend fun add(
        board: String,
        period: String,
        member: String,
        delta: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double>

    /** [member]'s score, or null when it has none. */
    public suspend fun score(board: String, period: String, member: String): SculkResult<Double?>

    /** [member]'s position by [order] and [ties], from zero, or null when it has no score. */
    public suspend fun position(board: String, period: String, member: String, order: ScoreOrder, ties: TieOrder): SculkResult<Long?>

    /** Up to [count] scores by [order] and [ties] from [offset], counted from zero. */
    public suspend fun range(
        board: String,
        period: String,
        order: ScoreOrder,
        ties: TieOrder,
        offset: Long,
        count: Int,
    ): SculkResult<List<StoredScore>>

    /** How many members have a score. */
    public suspend fun size(board: String, period: String): SculkResult<Long>

    /** Removes [member]'s score; true when it had one. */
    public suspend fun remove(board: String, period: String, member: String): SculkResult<Boolean>

    /** Removes every score of [period]. */
    public suspend fun clear(board: String, period: String): SculkResult<Unit>

    /** Removes every period of [board] whose id sorts before [period], as older periods' ids do. */
    public suspend fun clearBefore(board: String, period: String): SculkResult<Unit>

    /** Whether this store ranks equal scores by [ties]; every store ranks them by [TieOrder.KEY]. */
    public fun supports(ties: TieOrder): Boolean = ties == TieOrder.KEY

    @SculkExperimental
    public companion object {
        /** Scores in this process's memory, lost when it stops: for minigame rounds and tests. Ranks every [TieOrder]. */
        public fun memory(): LeaderboardStore = MemoryLeaderboardStore()

        /**
         * Scores in [table] of [database], created with its index when missing and brought up to date by
         * migrations recorded in `<table>_history`, on SQLite, MySQL, MariaDB or PostgreSQL. A rank is
         * one indexed count, the first entries one indexed range read, for every [TieOrder]. Fails with
         * the database's failure when the table cannot be created or migrated, and with
         * [studio.sculk.SculkFailure.UnsupportedCapability] on another engine. Throws
         * [IllegalArgumentException] when [table] is not a lower-case SQL identifier of at most 48
         * characters.
         */
        public suspend fun sql(database: Database, table: String = "sculk_leaderboards"): SculkResult<LeaderboardStore> =
            SqlLeaderboardStore.open(database, table)

        /**
         * Ranks straight from a table the plugin already keeps, one row per member, without copying a
         * score: [member] names the column holding each key as its [LeaderboardKey] writes it, such as a
         * dashed UUID, and [score] the numeric column ranked; a row whose score is null has no entry, and
         * with [scoreAbove] neither has one whose score is not above it, so `scoreAbove = 0.0` leaves
         * members who never scored, or whose season reset to zero, off the board. Size, rank and every
         * page count the same rows. [name] names a column holding each member's display name, which the
         * board's pages and snapshots then carry without a lookup per entry.
         * [time], a non-null column of any type that sorts by time such as epoch milliseconds, lets the
         * board rank equal scores by [TieOrder.EARLIEST_FIRST] or [TieOrder.LATEST_FIRST]. [period]
         * names a column holding the board's period ids (`d2026-12-14`, `w2026-12-14`, `m2026-12` or
         * `all`), so one table serves every period; without it the store serves only
         * [LeaderboardPeriod.AllTime] boards and a read for another period fails with
         * [studio.sculk.SculkFailure.UnsupportedCapability].
         *
         * The store never writes: every write fails with [studio.sculk.SculkFailure.UnsupportedCapability],
         * and clearing old periods is left to the plugin, which owns the rows. Names are quoted and so
         * matched exactly, as `sculk-data` repositories create them. Rank, top and around are indexed
         * reads when the table has an index on the period column if any, then [score], [time] and
         * [member]. Equal scores and times rank by [member] in its column's collation, which keeps those
         * reads on the index. Each member must have one row per period, which a primary key or unique
         * index on the period column if any and [member] ensures; on a case-insensitive collation,
         * MySQL's default, it also keeps two keys differing only in case from sharing a rank. Works on SQLite, MySQL, MariaDB and PostgreSQL. Fails with the database's failure
         * when the table or a column is missing, and with
         * [studio.sculk.SculkFailure.UnsupportedCapability] on another engine. Throws
         * [IllegalArgumentException] when a name is not a plain SQL identifier or [scoreAbove] is not finite.
         */
        public suspend fun query(
            database: Database,
            table: String,
            member: String,
            score: String,
            time: String? = null,
            period: String? = null,
            name: String? = null,
            scoreAbove: Double? = null,
        ): SculkResult<LeaderboardStore> =
            QueryLeaderboardStore.open(database, QueryColumns(table, member, score, time, period, name, scoreAbove))
    }
}

/**
 * A tie as [memory][LeaderboardStore.memory] and [sql][LeaderboardStore.sql] store it: oriented so that
 * by [order] a greater tie always ranks first on a highest-first board and a smaller one on a
 * lowest-first board, which lets one ascending index serve every combination. Zero for [TieOrder.KEY].
 */
internal fun tieOf(order: ScoreOrder, ties: TieOrder, at: Instant): Long {
    val millis = at.toEpochMilli()
    val latestFirst = when (ties) {
        TieOrder.KEY -> return 0L
        TieOrder.LATEST_FIRST -> true
        TieOrder.EARLIEST_FIRST -> false
    }
    return if (latestFirst == (order == ScoreOrder.HIGHEST_FIRST)) millis else -millis
}

/**
 * When a score was reached, read back from the [tie] [tieOf] stored for it by [order] and [ties]; null for
 * [TieOrder.KEY], and for a tie of 0 or the other sign, which a row written under another tie order holds.
 */
internal fun reachedAtOf(order: ScoreOrder, ties: TieOrder, tie: Long): Instant? {
    val latestFirst = when (ties) {
        TieOrder.KEY -> return null
        TieOrder.LATEST_FIRST -> true
        TieOrder.EARLIEST_FIRST -> false
    }
    val millis = if (latestFirst == (order == ScoreOrder.HIGHEST_FIRST)) tie else -tie
    return if (millis > 0) Instant.ofEpochMilli(millis) else null
}
