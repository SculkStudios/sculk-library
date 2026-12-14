@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import java.math.RoundingMode
import java.time.Instant
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DurationFormatTest {
    private fun Component.plain(): String = PlainTextComponentSerializer.plainText().serialize(this)

    @Test
    fun `the default writes the two largest parts that are not zero, abbreviated`() {
        assertEquals("2h 5m", (2.hours + 5.minutes + 30.seconds).humanize())
        assertEquals("1d 3h", (1.days + 3.hours + 59.minutes).humanize())
        assertEquals("45s", 45.seconds.humanize())
        assertEquals("1d", (1.days + 5.minutes).humanize())
        assertEquals("16d 2h", (16.days + 2.hours).humanize())
    }

    @Test
    fun `the long style writes parts out with plurals`() {
        assertEquals("1 day, 3 hours", DurationFormat.LONG.format(1.days + 3.hours))
        assertEquals("2 hours, 1 minute", DurationFormat.LONG.format(2.hours + 1.minutes))
        assertEquals("1 second", DurationFormat.LONG.format(1.seconds))
    }

    @Test
    fun `parts, the largest and the smallest part and precision are configurable`() {
        val all = DurationFormat(maxParts = 7, largest = DurationFormat.Part.YEARS, smallest = DurationFormat.Part.MILLISECONDS)
        assertEquals("1y 2w 3d 4h 5m 6s 7ms", all.format(365.days + 17.days + 4.hours + 5.minutes + 6.seconds + 7.milliseconds))
        assertEquals("48h", DurationFormat(largest = DurationFormat.Part.HOURS).format(2.days))
        assertEquals("2h", DurationFormat(maxParts = 1).format(2.hours + 59.minutes))
    }

    @Test
    fun `the remainder is dropped toward zero by default and rounding can carry into a larger part`() {
        assertEquals("59s", 59.9.seconds.humanize())
        val halfUp = DurationFormat(rounding = RoundingMode.HALF_UP)
        assertEquals("1h", halfUp.format(59.minutes + 59.6.seconds))
        assertEquals("1d", halfUp.format(23.hours + 59.minutes + 31.seconds))
        assertEquals("1s", DurationFormat(rounding = RoundingMode.UP).format(1.milliseconds))
    }

    @Test
    fun `zero, durations below the smallest part and negative durations`() {
        assertEquals("0s", Duration.ZERO.humanize())
        assertEquals("0s", 300.milliseconds.humanize())
        assertEquals("0 seconds", DurationFormat.LONG.format(Duration.ZERO))
        assertEquals("-2h 5m", (-(2.hours + 5.minutes)).humanize())
        assertEquals("0s", (-300).milliseconds.humanize())
    }

    @Test
    fun `an infinite duration or a contradictory format is a programming error`() {
        assertThrows<IllegalArgumentException> { Duration.INFINITE.humanize() }
        assertThrows<IllegalArgumentException> { DurationFormat(maxParts = 0) }
        assertThrows<IllegalArgumentException> {
            DurationFormat(largest = DurationFormat.Part.SECONDS, smallest = DurationFormat.Part.HOURS)
        }
    }

    @Test
    fun `a countdown clock shows minutes and seconds, then hours, rounding seconds up`() {
        assertEquals("04:59", (4.minutes + 59.seconds).toClock())
        assertEquals("04:59", (4.minutes + 58.2.seconds).toClock())
        assertEquals("1:02:03", (1.hours + 2.minutes + 3.seconds).toClock())
        assertEquals("26:00:00", 26.hours.toClock())
        assertEquals("00:01", 1.milliseconds.toClock())
        assertEquals("00:00", Duration.ZERO.toClock())
        assertEquals("-00:05", (-5).seconds.toClock())
        assertEquals("04:58", DurationFormat.clock(4.minutes + 58.7.seconds, RoundingMode.DOWN))
    }

    @Test
    fun `a duration renders through translations, falling back to English for missing parts`() {
        val translations = Translations.of(
            Locale.ENGLISH,
            mapOf(
                Locale.of("nl") to mapOf(
                    "duration.hours.one" to "<count> uur",
                    "duration.hours.other" to "<count> uur",
                    "duration.minutes.one" to "<count> minuut",
                    "duration.minutes.other" to "<count> minuten",
                    "duration.separator" to " en ",
                    "duration.short.hours.other" to "<count>u",
                ),
                Locale.ENGLISH to emptyMap(),
            ),
        )
        val dutch = Locale.of("nl")
        assertEquals("2 uur en 5 minuten", DurationFormat.LONG.render(2.hours + 5.minutes, translations, dutch).plain())
        assertEquals("1 day en 1 uur", DurationFormat.LONG.render(1.days + 1.hours, translations, dutch).plain())
        assertEquals("2u 5m", DurationFormat.DEFAULT.render(2.hours + 5.minutes, translations, dutch).plain())
        assertEquals("2 hours, 5 minutes", DurationFormat.LONG.render(2.hours + 5.minutes, translations, Locale.ENGLISH).plain())
    }

    @Test
    fun `relative times read as past, future or now`() {
        assertEquals("3 minutes ago", RelativeTime.DEFAULT.format((-3).minutes - 20.seconds))
        assertEquals("in 5 seconds", RelativeTime.DEFAULT.format(5.seconds))
        assertEquals("now", RelativeTime.DEFAULT.format(400.milliseconds))
        val now = Instant.parse("2026-12-14T12:00:00Z")
        assertEquals("2 days ago", RelativeTime.DEFAULT.format(Instant.parse("2026-12-12T08:00:00Z"), now))
        assertEquals("in 1 hour", RelativeTime.DEFAULT.format(Instant.parse("2026-12-14T13:30:00Z"), now))
    }

    @Test
    fun `relative times render through translations with the distance inserted as a component`() {
        val translations = Translations.of(
            Locale.of("nl"),
            mapOf(
                Locale.of("nl") to mapOf(
                    "relative.past" to "<time> geleden",
                    "relative.future" to "over <time>",
                    "duration.minutes.one" to "<count> minuut",
                    "duration.minutes.other" to "<count> minuten",
                ),
            ),
        )
        val dutch = Locale.of("nl")
        assertEquals("3 minuten geleden", RelativeTime.DEFAULT.render((-3).minutes, translations, dutch).plain())
        assertEquals("over 1 minuut", RelativeTime.DEFAULT.render(1.minutes, translations, dutch).plain())
        assertEquals("now", RelativeTime.DEFAULT.render(Duration.ZERO, translations, dutch).plain())
    }
}
