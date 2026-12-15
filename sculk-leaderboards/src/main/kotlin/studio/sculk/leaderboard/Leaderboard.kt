package studio.sculk.leaderboard

import net.kyori.adventure.text.Component
import studio.sculk.FailureReporter
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.text.Text
import studio.sculk.time.SculkClock
import java.time.Instant

/**
 * A key's place on a board: its [rank], counted from 1, its [score], and the display [name] its store read
 * with the score, as [LeaderboardStore.query] with a name column does; null from other stores and from
 * [Leaderboard.entry].
 *
 * [reachedAt] is when the key reached its score, read with it on a board that ranks equal scores by time
 * ([TieOrder.EARLIEST_FIRST] or [TieOrder.LATEST_FIRST]): from [LeaderboardStore.memory] and
 * [LeaderboardStore.sql], and from [LeaderboardStore.query] when its time column holds epoch milliseconds
 * or a timestamp. Null under [TieOrder.KEY], from other stores and from [Leaderboard.entry].
 */
@SculkExperimental
public data class LeaderboardEntry<K : Any>(
    public val rank: Long,
    public val key: K,
    public val score: Double,
    public val name: String? = null,
    public val reachedAt: Instant? = null,
)

/**
 * A board's first entries as of [at], with each key's display [names], kept so placeholders and
 * holograms read it without waiting: see [Leaderboard.snapshot].
 */
@SculkExperimental
public class LeaderboardSnapshot<K : Any>(
    /** The first entries, best first. */
    public val entries: List<LeaderboardEntry<K>>,
    /** The display name of each key in [entries] that has one. */
    public val names: Map<K, String>,
    /** The period these entries belong to, such as `d2026-12-14`, or `all`. */
    public val period: String,
    /** When the entries were read; [Instant.EPOCH] for the empty snapshot before the first refresh. */
    public val at: Instant,
) {
    /** The entry at [rank], counted from 1, or null when the board has fewer entries. */
    public fun entry(rank: Int): LeaderboardEntry<K>? = entries.getOrNull(rank - 1)

    /** The display name of [entry]'s key, or its key written as text when it has none. */
    public fun nameOf(entry: LeaderboardEntry<K>): String = names[entry.key] ?: entry.key.toString()

    /**
     * One line per entry from [template], a trusted MiniMessage template rendered with [text], where
     * `<rank>`, `<name>` and `<score>` are inserted unparsed; [score] writes a score.
     */
    public fun lines(
        template: String = DEFAULT_LINE,
        text: Text = Text.DEFAULT,
        score: (Double) -> String = Leaderboard.Companion::formatScore,
    ): List<Component> = entries.map { entry ->
        text.render(template, "rank" to entry.rank, "name" to nameOf(entry), "score" to score(entry.score))
    }

    override fun toString(): String = "LeaderboardSnapshot($period, ${entries.size} entries, at $at)"

    @SculkExperimental
    public companion object {
        /** `1. Notch - 42`, dimmed around the name and score. */
        public const val DEFAULT_LINE: String = "<gray><rank>.</gray> <name> <gray>-</gray> <score>"
    }
}

/**
 * A named board ranking keys of type [K], players by UUID or anything else, by a numeric score.
 *
 * Every member suspends without blocking a thread and touches no world, so it may be called from any
 * coroutine. Reads and writes go to the [LeaderboardStore] it was opened with and apply to the current
 * [LeaderboardPeriod]; when a new period starts, the next call writes to an empty board and the board
 * clears the periods older than [LeaderboardSettings.keepPeriods]. A score must be finite; NaN or an
 * infinity throws [IllegalArgumentException]. A store failure is returned, never thrown.
 *
 * The [snapshot] keeps the first [LeaderboardSettings.snapshotSize] entries with display names for
 * readers that must not wait, such as placeholders and holograms; it is refreshed on a schedule or by
 * [refresh]. Owned by the scope it was opened in: closing either stops the refreshes, and every call
 * afterwards fails with [studio.sculk.SculkFailure.Closed].
 */
@SculkExperimental
public interface Leaderboard<K : Any> : SculkHandle {
    public val settings: LeaderboardSettings

    /** The latest refreshed first entries; empty until the first refresh. Never waits. */
    public val snapshot: LeaderboardSnapshot<K>

    /** Sets [key]'s score to [score], replacing what it had. */
    public suspend fun record(key: K, score: Double): SculkResult<Unit>

    /**
     * Keeps [score] only if it ranks better than [key]'s current score, as a best time or a high
     * score does, and returns the score now held.
     */
    public suspend fun recordBest(key: K, score: Double): SculkResult<Double>

    /** Adds [delta] to [key]'s score, starting from zero, and returns the new score: a kill, a point. */
    public suspend fun add(key: K, delta: Double): SculkResult<Double>

    /** [key]'s score, or null when it has none in the current period. */
    public suspend fun score(key: K): SculkResult<Double?>

    /** [key]'s rank, counted from 1, or null when it has no score in the current period. */
    public suspend fun rank(key: K): SculkResult<Long?>

    /** [key]'s rank and score, or null when it has no score in the current period. */
    public suspend fun entry(key: K): SculkResult<LeaderboardEntry<K>?>

    /** The first [count] entries, best first. */
    public suspend fun top(count: Int): SculkResult<List<LeaderboardEntry<K>>>

    /**
     * The first [count] entries of the period [back] periods before the current one, best first, as it
     * stood when it ended: `top(10, back = 1)` is last week's winners on a weekly board. Zero is the current
     * period. A period stays readable while the board keeps it, so [back] is below
     * [LeaderboardSettings.keepPeriods], and zero on an [LeaderboardPeriod.AllTime] board; anything else
     * throws [IllegalArgumentException]. Its id is `settings.period.idOf(now, back)`.
     */
    public suspend fun top(count: Int, back: Int): SculkResult<List<LeaderboardEntry<K>>>

    /** [count] entries from [rank], counted from 1: a page of a long board. */
    public suspend fun page(rank: Long, count: Int): SculkResult<List<LeaderboardEntry<K>>>

    /**
     * [key]'s entry with up to [count] entries above and [count] below it; empty when [key] has no
     * score. For "you are 1,204th" with the neighbours to beat.
     */
    public suspend fun around(key: K, count: Int): SculkResult<List<LeaderboardEntry<K>>>

    /** How many keys have a score in the current period. */
    public suspend fun size(): SculkResult<Long>

    /** Removes [key]'s score from the current period; true when it had one. */
    public suspend fun remove(key: K): SculkResult<Boolean>

    /** Empties the current period. */
    public suspend fun reset(): SculkResult<Unit>

    /** When the current period ends and an empty board begins, or null for [LeaderboardPeriod.AllTime]. */
    public fun nextReset(): Instant?

    /** Reads the first entries and their names into a new [snapshot] now, and returns it. */
    public suspend fun refresh(): SculkResult<LeaderboardSnapshot<K>>

    /**
     * Calls [listener] with each refreshed snapshot whose entries or names differ from the last, on the
     * thread that refreshed. It must be quick and thread-safe. Lasts until the returned handle or the
     * board closes.
     */
    public fun onRefresh(listener: (LeaderboardSnapshot<K>) -> Unit): SculkHandle

    @SculkExperimental
    public companion object {
        /**
         * Opens the board [settings] names in [store], owned by [scope], for keys stored by [keys].
         * [names] gives a key's display name for snapshots, such as a player's name from
         * `sculk-profiles`; an entry that carries its own [LeaderboardEntry.name] keeps it without asking
         * [names], and a key without one shows as itself. Refreshes run in the scope's async
         * context, and one that fails is reported to [onFailure] once until a refresh succeeds again.
         * [clock] decides the current period and when each score was reached. Throws
         * [IllegalStateException] when [scope] is closed, and [IllegalArgumentException] when [store]
         * cannot rank ties by [LeaderboardSettings.ties] ([LeaderboardStore.supports]).
         */
        public fun <K : Any> open(
            scope: SculkScope,
            settings: LeaderboardSettings,
            store: LeaderboardStore,
            keys: LeaderboardKey<K>,
            names: (suspend (K) -> String?)? = null,
            clock: SculkClock = SculkClock.SYSTEM,
            onFailure: FailureReporter = scope.failures,
        ): Leaderboard<K> {
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; a leaderboard opened in it would never close." }
            return StoreBackedLeaderboard(scope, settings, store, keys, names, clock, onFailure).also(StoreBackedLeaderboard<K>::start)
        }

        /** A score written as players read it: whole numbers without a decimal point, `42`; others as they are, `12.5`. */
        public fun formatScore(score: Double): String =
            if (score == Math.rint(score) && kotlin.math.abs(score) < WHOLE_LIMIT) score.toLong().toString() else score.toString()

        private const val WHOLE_LIMIT = 1e15
    }
}
