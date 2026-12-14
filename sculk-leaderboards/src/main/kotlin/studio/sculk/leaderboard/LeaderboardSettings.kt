package studio.sculk.leaderboard

import studio.sculk.annotation.SculkExperimental
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Which end of a board ranks first. */
@SculkExperimental
public enum class ScoreOrder {
    /** The highest score is first: kills, points, coins. */
    HIGHEST_FIRST,

    /** The lowest score is first: race times, deaths. */
    LOWEST_FIRST,
}

/**
 * How a board ranks equal scores. Keys still tied after it rank by key: the greater key first on a
 * [ScoreOrder.HIGHEST_FIRST] board and the smaller first on a [ScoreOrder.LOWEST_FIRST] one, as Valkey
 * orders them.
 *
 * A key reached its score when the score last changed: writing the score it already has, or a
 * `recordBest` that keeps the old one, leaves that time as it was.
 */
@SculkExperimental
public enum class TieOrder {
    /** By key alone. Every store ranks this way. */
    KEY,

    /** The key that reached its score first ranks first: the first to 100 kills stays ahead of the second. */
    EARLIEST_FIRST,

    /** The key that reached its score most recently ranks first: the latest vote wins. */
    LATEST_FIRST,
}

/**
 * The window a board ranks scores in. [AllTime] never resets; the others start an empty board at the
 * start of each day, week or month in their zone, and a period's scores stay readable until the board
 * clears it ([LeaderboardSettings.keepPeriods]).
 */
@SculkExperimental
public sealed class LeaderboardPeriod {
    /** The id of the period [at] falls in, which sorts by time: `d2026-12-14`. */
    internal abstract fun id(at: Instant): String

    /** The id of the period [back] periods before the one [at] falls in. */
    internal abstract fun id(at: Instant, back: Int): String

    /** When the period [at] falls in ends and the next begins; null for [AllTime]. */
    public abstract fun next(at: Instant): Instant?

    /** One board for all time. */
    @SculkExperimental
    public data object AllTime : LeaderboardPeriod() {
        override fun id(at: Instant): String = "all"

        override fun id(at: Instant, back: Int): String = "all"

        override fun next(at: Instant): Instant? = null
    }

    /** A new board every day at midnight in [zone]. */
    @SculkExperimental
    public data class Daily(public val zone: ZoneId = ZoneOffset.UTC) : LeaderboardPeriod() {
        override fun id(at: Instant): String = id(at, 0)

        override fun id(at: Instant, back: Int): String = "d${LocalDate.ofInstant(at, zone).minusDays(back.toLong())}"

        override fun next(at: Instant): Instant = LocalDate.ofInstant(at, zone).plusDays(1).atStartOfDay(zone).toInstant()
    }

    /** A new board every week at midnight on [firstDay] in [zone]. */
    @SculkExperimental
    public data class Weekly(public val zone: ZoneId = ZoneOffset.UTC, public val firstDay: DayOfWeek = DayOfWeek.MONDAY) :
        LeaderboardPeriod() {
        private fun start(at: Instant): LocalDate = LocalDate.ofInstant(at, zone).with(TemporalAdjusters.previousOrSame(firstDay))

        override fun id(at: Instant): String = id(at, 0)

        override fun id(at: Instant, back: Int): String = "w${start(at).minusWeeks(back.toLong())}"

        override fun next(at: Instant): Instant = start(at).plusWeeks(1).atStartOfDay(zone).toInstant()
    }

    /** A new board on the first of every month at midnight in [zone]. */
    @SculkExperimental
    public data class Monthly(public val zone: ZoneId = ZoneOffset.UTC) : LeaderboardPeriod() {
        private fun start(at: Instant): LocalDate = LocalDate.ofInstant(at, zone).withDayOfMonth(1)

        override fun id(at: Instant): String = id(at, 0)

        override fun id(at: Instant, back: Int): String = "m${start(at).minusMonths(back.toLong()).toString().substring(0, MONTH)}"

        override fun next(at: Instant): Instant = start(at).plusMonths(1).atStartOfDay(zone).toInstant()

        private companion object {
            const val MONTH = 7
        }
    }
}

/**
 * How a board's members are stored: written as text of 1 to 128 characters and read back. A stored
 * key that no longer reads is left out of every answer.
 */
@SculkExperimental
public class LeaderboardKey<K : Any> private constructor(private val write: (K) -> String, private val read: (String) -> K?) {
    internal fun encode(key: K): String = write(key).also {
        require(it.length in 1..MAX_LENGTH) { "A leaderboard key is 1 to $MAX_LENGTH characters, not ${it.length}: '${it.take(32)}'." }
    }

    internal fun decode(text: String): K? = runCatching { read(text) }.getOrNull()

    @SculkExperimental
    public companion object {
        private const val MAX_LENGTH = 128

        /** Players by UUID, stored in their usual dashed, lower-case form. */
        public val UUID: LeaderboardKey<UUID> =
            LeaderboardKey({ id: UUID -> id.toString() }, { text -> runCatching { java.util.UUID.fromString(text) }.getOrNull() })

        /** Any text as it is: a team, a guild, a faction. */
        public val STRING: LeaderboardKey<String> = LeaderboardKey({ it }, { it })

        /** Keys written by [write] and read back by [read], which returns null for text that is not a key. */
        public fun <K : Any> of(write: (K) -> String, read: (String) -> K?): LeaderboardKey<K> = LeaderboardKey(write, read)
    }
}

/**
 * A board's name and rules.
 *
 * [order] says which end ranks first and [ties] how equal scores rank. [name] is 1 to 48 lower-case letters, digits, `_` or `-`, unique per store, and also names the board's
 * placeholders (`<top_kills_1_name>`). On each new [period] the board clears every period older than the
 * last [keepPeriods], the current one counted, so with the default two last week's board stays readable
 * this week. The [LeaderboardSnapshot] holds the first [snapshotSize] entries and is refreshed every
 * [refreshEvery], or only by `refresh()` when that is null. Anything out of range throws
 * [IllegalArgumentException].
 */
@SculkExperimental
public class LeaderboardSettings(
    public val name: String,
    public val order: ScoreOrder = ScoreOrder.HIGHEST_FIRST,
    public val period: LeaderboardPeriod = LeaderboardPeriod.AllTime,
    public val keepPeriods: Int = 2,
    public val snapshotSize: Int = 10,
    public val refreshEvery: Duration? = 30.seconds,
    public val ties: TieOrder = TieOrder.KEY,
) {
    init {
        require(NAME.matches(name)) { "A leaderboard name is 1 to 48 lower-case letters, digits, '_' or '-', not '$name'." }
        require(keepPeriods >= 1) { "keepPeriods is at least 1, the current period, not $keepPeriods." }
        require(snapshotSize in 1..MAX_SNAPSHOT) { "snapshotSize is from 1 to $MAX_SNAPSHOT, not $snapshotSize." }
        require(refreshEvery == null || (refreshEvery.isPositive() && refreshEvery.isFinite())) {
            "refreshEvery is a positive, finite duration or null, not $refreshEvery."
        }
    }

    override fun toString(): String = "LeaderboardSettings($name, order=$order, ties=$ties, period=$period, keepPeriods=$keepPeriods, " +
        "snapshotSize=$snapshotSize, refreshEvery=$refreshEvery)"

    private companion object {
        val NAME = Regex("[a-z0-9_-]{1,48}")
        const val MAX_SNAPSHOT = 1000
    }
}
