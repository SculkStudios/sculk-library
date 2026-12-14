@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import java.time.Instant
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration

/**
 * Times relative to now: `3 minutes ago`, `in 5 seconds`, `now`. The distance is written by
 * [distance], one written-out part by default; a distance shorter than [nowWithin] is `now`.
 * Immutable and thread-safe.
 */
@SculkExperimental
public class RelativeTime(
    /** How the distance is written: `3 minutes` in `3 minutes ago`. */
    public val distance: DurationFormat = DurationFormat(style = DurationFormat.Style.LONG, maxParts = 1),
    /** A distance shorter than this is `now`; zero writes even a nanosecond as a distance. */
    public val nowWithin: Duration = 1.seconds,
) {
    init {
        require(!nowWithin.isNegative() && nowWithin.isFinite()) { "nowWithin is zero or a positive, finite duration, not $nowWithin." }
    }

    /** [offset] from now in English: negative is past, `3 minutes ago`; positive is future, `in 5 seconds`. */
    public fun format(offset: Duration): String = when {
        offset.absoluteValue < nowWithin -> "now"
        offset.isNegative() -> "${distance.format(offset.absoluteValue)} ago"
        else -> "in ${distance.format(offset)}"
    }

    /** [time] relative to [now] in English: `3 minutes ago` when [time] is before [now]. */
    public fun format(time: Instant, now: Instant): String = format(java.time.Duration.between(now, time).toKotlinDuration())

    /**
     * [offset] from now in [locale] from [translations]: the template `<keys>.past` (`<time> ago`),
     * `<keys>.future` (`in <time>`) or `<keys>.now` (`now`), with `<time>` the distance as
     * [DurationFormat.render] writes it from the same translations. A template the translations lack
     * falls back to English.
     */
    public fun render(
        offset: Duration,
        translations: Translations,
        locale: Locale,
        keys: String = DEFAULT_KEYS,
        durationKeys: String = DurationFormat.DEFAULT_KEYS,
    ): Component {
        val (key, english) = when {
            offset.absoluteValue < nowWithin -> "$keys.now" to "now"
            offset.isNegative() -> "$keys.past" to "<time> ago"
            else -> "$keys.future" to "in <time>"
        }
        val time = distance.render(offset.absoluteValue, translations, locale, durationKeys)
        // The English fallback is a constant template; only the distance, a built component, goes into it.
        return translations.text.render(translations.template(key, locale) ?: english, "time" to time)
    }

    /** [time] relative to [now] in [locale], as [render] with an offset does. */
    public fun render(time: Instant, now: Instant, translations: Translations, locale: Locale): Component =
        render(java.time.Duration.between(now, time).toKotlinDuration(), translations, locale)

    override fun toString(): String = "RelativeTime(distance=$distance, nowWithin=$nowWithin)"

    @SculkExperimental
    public companion object {
        /** The key prefix [render] reads by default: `relative.past`. */
        public const val DEFAULT_KEYS: String = "relative"

        /** One written-out part, and `now` within a second: `3 minutes ago`, `in 2 days`. */
        public val DEFAULT: RelativeTime = RelativeTime()
    }
}
