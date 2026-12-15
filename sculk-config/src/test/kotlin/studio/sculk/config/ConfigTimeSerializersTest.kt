@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class VoteSchedule(
    @Contextual val zone: ZoneId = ZoneId.of("Europe/Amsterdam"),
    @Contextual val resetAt: LocalTime = LocalTime.of(0, 0),
    @Contextual val resetDay: DayOfWeek = DayOfWeek.MONDAY,
    val reminderZone: String = "UTC",
)

/** Time zones, times of day and weekdays as an operator types them, and the check for a zone kept as text. */
class ConfigTimeSerializersTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("schedule.yml")

    @Test
    fun `a zone, a time and a day are written as an operator would type them`() {
        SculkConfig.load<VoteSchedule>(file).getOrThrow()
        val written = file.readText()
        listOf("zone: Europe/Amsterdam", "reset-at: 00:00", "reset-day: monday").forEach { line ->
            assertTrue(line in written, "'$line' missing from:\n$written")
        }
    }

    @Test
    fun `offsets, single-digit hours, seconds and short day names are read`() {
        file.writeText("zone: +02:00\nreset-at: 9:30\nreset-day: SAT\n")
        val value = SculkConfig.load<VoteSchedule>(file).getOrThrow().value
        assertEquals(VoteSchedule(ZoneId.of("+02:00"), LocalTime.of(9, 30), DayOfWeek.SATURDAY), value)
        file.writeText("zone: UTC\nreset-at: '21:00:15'\nreset-day: Sunday\n")
        val later = SculkConfig.load<VoteSchedule>(file).getOrThrow().value
        assertEquals(VoteSchedule(ZoneId.of("UTC"), LocalTime.of(21, 0, 15), DayOfWeek.SUNDAY), later)
    }

    @Test
    fun `a zone, time or day that is not one is refused with an example of what is`() {
        val cases = mapOf(
            "zone: Mars/Olympus\n" to "a time zone such as Europe/Amsterdam",
            "reset-at: 25:00\n" to "a time of day such as 09:30",
            "reset-at: noon\n" to "a time of day such as 09:30",
            "reset-day: someday\n" to "a day of the week such as monday",
        )
        for ((text, expected) in cases) {
            file.writeText(text)
            val failure = SculkConfig.load<VoteSchedule>(file)
            assertInstanceOf(SculkFailure::class.java, failure, text)
            assertTrue(expected in (failure as SculkFailure).message, "${failure.message} for $text")
        }
    }

    @Test
    fun `a zone kept as text is checked by the validation rule`() {
        file.writeText("reminder-zone: Europe/Nowhere\n")
        val failure = SculkConfig.load<VoteSchedule>(file) {
            validate { zone("reminder-zone", it.reminderZone) }
        }
        assertInstanceOf(SculkFailure::class.java, failure)
        assertTrue("reminder-zone" in (failure as SculkFailure).message, failure.message)
        file.writeText("reminder-zone: America/New_York\n")
        SculkConfig.load<VoteSchedule>(file) { validate { zone("reminder-zone", it.reminderZone) } }.getOrThrow()
    }
}
