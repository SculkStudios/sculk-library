@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.util.Locale
import kotlin.time.Duration

/**
 * Writes a [Duration] the way players read it: `2h 5m` in the [Style.SHORT] style, `2 hours, 5 minutes`
 * in [Style.LONG], or in any language through [render] and a [Translations].
 *
 * A duration is shown in [Part]s from [largest] down to [smallest], at most [maxParts] of them counted
 * from the largest part that is not zero, and parts that are zero are left out: with two parts,
 * 1 day 0 hours 5 minutes is `1d`. What lies below the last part counted is dropped by [rounding],
 * toward zero by default, so a cooldown of 59.9 seconds shows `59s`; [rounding] applies to the size of
 * the duration, whatever its sign, and a negative duration is written with a leading `-`. A duration
 * shorter than [smallest] is `0s` or `0 seconds`. Immutable and thread-safe; an infinite duration throws.
 */
@SculkExperimental
public class DurationFormat(
    /** Abbreviated (`2h 5m`) or written out (`2 hours, 5 minutes`). */
    public val style: Style = Style.SHORT,
    /** The most parts shown, counted from the largest that is not zero. */
    public val maxParts: Int = 2,
    /** The largest part used: with [Part.HOURS], two days are `48h`. */
    public val largest: Part = Part.DAYS,
    /** The smallest part used; anything below it is dropped by [rounding]. */
    public val smallest: Part = Part.SECONDS,
    /** How the remainder below the last part shown is dropped. */
    public val rounding: RoundingMode = RoundingMode.DOWN,
) {
    init {
        require(maxParts >= 1) { "maxParts is at least 1, not $maxParts." }
        require(largest.ordinal <= smallest.ordinal) { "The largest part, $largest, is smaller than the smallest, $smallest." }
        require(rounding != RoundingMode.UNNECESSARY) { "rounding must say how to drop a remainder, not UNNECESSARY." }
    }

    /** Abbreviated or written-out parts. */
    @SculkExperimental
    public enum class Style {
        /** `2h 5m`: each part is its count and a letter, separated by spaces. */
        SHORT,

        /** `2 hours, 5 minutes`: each part is its count and its name, separated by commas. */
        LONG,
    }

    /**
     * The parts a duration is written in, largest first. A year is 365 days and a week 7: a duration is
     * a length of time, not a span of the calendar.
     */
    @SculkExperimental
    public enum class Part(
        /** The letter or letters [Style.SHORT] writes after a count: `h`. */
        public val symbol: String,
        private val singular: String,
        private val plural: String,
        internal val nanos: BigInteger,
    ) {
        YEARS("y", "year", "years", days(365)),
        WEEKS("w", "week", "weeks", days(7)),
        DAYS("d", "day", "days", days(1)),
        HOURS("h", "hour", "hours", BigInteger.valueOf(3_600_000_000_000)),
        MINUTES("m", "minute", "minutes", BigInteger.valueOf(60_000_000_000)),
        SECONDS("s", "second", "seconds", BigInteger.valueOf(1_000_000_000)),
        MILLISECONDS("ms", "millisecond", "milliseconds", BigInteger.valueOf(1_000_000)),
        ;

        /** The last segment of this part's translation keys: `hours` in `duration.hours.one`. */
        public val key: String = name.lowercase(Locale.ROOT)

        internal fun english(count: Long, style: Style): String =
            if (style == Style.SHORT) "$count$symbol" else "$count ${if (count == 1L) singular else plural}"
    }

    /** [duration] in English: `2h 5m`, or `2 hours, 5 minutes` in the long style. */
    public fun format(duration: Duration): String {
        val (negative, parts) = parts(duration)
        val separator = if (style == Style.SHORT) " " else ", "
        return (if (negative) "-" else "") + parts.joinToString(separator) { (part, count) -> part.english(count, style) }
    }

    /**
     * [duration] in [locale] from [translations]. Each part is the plural form of `<keys>.<part>` for
     * its count ([Style.LONG]) or of `<keys>.short.<part>` ([Style.SHORT]), such as
     * `duration.hours.one=<count> hour`, `duration.hours.other=<count> hours`, `duration.short.hours.other=<count>h`;
     * parts are joined by the template `<keys>.separator` or `<keys>.short.separator`. A key the
     * translations lack falls back to the English [format] writes, so a bundle may translate only some parts.
     */
    public fun render(duration: Duration, translations: Translations, locale: Locale, keys: String = DEFAULT_KEYS): Component {
        val (negative, parts) = parts(duration)
        val prefix = if (style == Style.SHORT) "$keys.short" else keys
        val separator = translations.template("$prefix.separator", locale)?.let { translations.text.render(it) }
            ?: Component.text(if (style == Style.SHORT) " " else ", ")
        val builder = Component.text()
        if (negative) builder.append(Component.text("-"))
        parts.forEachIndexed { index, (part, count) ->
            if (index > 0) builder.append(separator)
            val form = translations.pluralForm("$prefix.${part.key}", count, locale)
            val shown = form?.let { translations.text.render(it.template, "count" to count) }
            builder.append(shown ?: Component.text(part.english(count, style)))
        }
        return builder.build()
    }

    /** Whether [duration] is negative and shown as anything but zero, and the parts it is written in. */
    private fun parts(duration: Duration): Pair<Boolean, List<Pair<Part, Long>>> {
        require(duration.isFinite()) { "Cannot write an infinite duration." }
        val size = duration.absoluteValue.toComponents { seconds, nanoseconds ->
            BigInteger.valueOf(seconds).multiply(BILLION).add(BigInteger.valueOf(nanoseconds.toLong()))
        }
        val units = Part.entries.subList(largest.ordinal, smallest.ordinal + 1)
        val last = lastShown(units, size)
        val rounded = BigDecimal(size).divide(BigDecimal(last.nanos), 0, rounding).toBigInteger().multiply(last.nanos)
        // Rounding up can reach a larger leading part, 59m 59s shown as 1h; the parts are counted from it again.
        val shown = units.subList(units.indexOf(leading(units, rounded)), units.indexOf(lastShown(units, rounded)) + 1)
        var rest = rounded
        val parts = shown.mapNotNull { part ->
            val (count, remainder) = rest.divideAndRemainder(part.nanos)
            rest = remainder
            if (count.signum() == 0) null else part to count.toLong()
        }
        if (parts.isEmpty()) return false to listOf(shown.last() to 0L)
        return duration.isNegative() to parts
    }

    private fun leading(units: List<Part>, size: BigInteger): Part = units.firstOrNull { size >= it.nanos } ?: units.last()

    private fun lastShown(units: List<Part>, size: BigInteger): Part =
        units[minOf(units.indexOf(leading(units, size)) + maxParts - 1, units.lastIndex)]

    override fun toString(): String =
        "DurationFormat(style=$style, maxParts=$maxParts, largest=$largest, smallest=$smallest, rounding=$rounding)"

    @SculkExperimental
    public companion object {
        /** The key prefix [render] reads by default: `duration.hours.one`. */
        public const val DEFAULT_KEYS: String = "duration"

        private val BILLION = BigInteger.valueOf(1_000_000_000)
        private const val SECONDS_PER_HOUR = 3600L
        private const val SECONDS_PER_MINUTE = 60L

        /** Two parts from days to seconds, abbreviated: `2h 5m`, `1d 3h`, `45s`. */
        public val DEFAULT: DurationFormat = DurationFormat()

        /** Two parts from days to seconds, written out: `2 hours, 5 minutes`, `1 day, 3 hours`. */
        public val LONG: DurationFormat = DurationFormat(style = Style.LONG)

        /**
         * [duration] as a countdown clock: `04:59` below an hour, `1:02:03` from an hour, hours
         * growing past 24 rather than turning into days. Seconds round by [rounding], away from zero by
         * default, so a countdown shows `00:01` until it ends and `00:00` only when it has; a negative
         * duration is written with a leading `-`. An infinite duration throws.
         */
        public fun clock(duration: Duration, rounding: RoundingMode = RoundingMode.UP): String {
            require(duration.isFinite()) { "Cannot write an infinite duration as a clock." }
            require(rounding != RoundingMode.UNNECESSARY) { "rounding must say how to drop a remainder, not UNNECESSARY." }
            val nanos = duration.absoluteValue.toComponents { seconds, nanoseconds ->
                BigInteger.valueOf(seconds).multiply(BILLION).add(BigInteger.valueOf(nanoseconds.toLong()))
            }
            val total = BigDecimal(nanos).divide(BigDecimal(BILLION), 0, rounding).toLong()
            val hours = total / SECONDS_PER_HOUR
            val minutes = total % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
            val seconds = total % SECONDS_PER_MINUTE
            val sign = if (duration.isNegative() && total != 0L) "-" else ""
            val clock = if (hours > 0) {
                "$hours:${two(minutes)}:${two(seconds)}"
            } else {
                "${two(minutes)}:${two(seconds)}"
            }
            return sign + clock
        }

        private fun two(value: Long): String = value.toString().padStart(2, '0')
    }
}

/** This duration in English with [DurationFormat.DEFAULT]: `2h 5m`. */
@SculkExperimental
public fun Duration.humanize(): String = DurationFormat.DEFAULT.format(this)

/** This duration as a countdown clock with [DurationFormat.clock]: `04:59`, `1:02:03`. */
@SculkExperimental
public fun Duration.toClock(): String = DurationFormat.clock(this)

// Top level rather than in the companion: Part's constants are built while the companion may still be initialising.
private fun days(count: Long): BigInteger = BigInteger.valueOf(count * 86_400_000_000_000)
