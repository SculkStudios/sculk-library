@file:OptIn(SculkExperimental::class)

package studio.sculk.task

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeExecutor
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.seconds

class ReloadableScheduleTest {
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val clock = FakeClock(Instant.parse("2026-01-01T00:00:30Z"))

    private fun every(expression: String) = (CronExpression.parse(expression) as SculkResult.Success).value

    // One tick of game time is one tick of the fake clock, as on a server running at 20 TPS.
    private fun run(ticks: Int) = repeat(ticks) {
        clock.advanceTicks(1)
        executor.tick()
    }

    @Test
    fun `a repeating schedule runs at once when its period shrinks below the time already waited`() {
        var period = 10.seconds
        val runs = mutableListOf<Long>()
        scope.repeating(every = { period }) { runs += executor.currentTick }
        executor.tick(101)
        period = 2.seconds
        executor.tick(69)
        // The wait in progress ends at its next check, tick 121, then the new period of 40 ticks applies.
        assertEquals(listOf(1L, 121L, 161L), runs)
    }

    @Test
    fun `a repeating schedule waits out a period that grows`() {
        var period = 2.seconds
        val runs = mutableListOf<Long>()
        scope.repeating(every = { period }) {
            runs += executor.currentTick
            period = 5.seconds
        }
        executor.tick(250)
        assertEquals(listOf(1L, 101L, 201L), runs)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `a cron schedule follows a zone that changes while it waits`() {
        var zone: ZoneId = ZoneOffset.UTC
        val runs = mutableListOf<Instant>()
        scope.cron({ every("30 * * * *") }, { zone }, clock = clock) { runs += clock.now() }
        run(20 * 60 * 5)
        // At +00:15, minute 30 of local time is 00:15 UTC, sooner than 00:30 UTC.
        zone = ZoneOffset.ofHoursMinutes(0, 15)
        run(20 * 60 * 15)
        assertEquals(1, runs.size)
        val late = java.time.Duration.between(Instant.parse("2026-01-01T00:15:00Z"), runs.single())
        assertTrue(!late.isNegative && late <= java.time.Duration.ofSeconds(1), "ran $late after 00:15")
    }

    @Test
    fun `a cron schedule reads its functions on the owner it runs on, from the first check on`() {
        val spawn = ExecutionContext.Region(WorldKey("minecraft:overworld"), 100, 100)
        val owned = mutableListOf<Boolean>()
        scope.launch {
            scope.cron(
                cron = {
                    owned += executor.owns(spawn)
                    every("* * * * *")
                },
                zone = {
                    owned += executor.owns(spawn)
                    ZoneOffset.UTC
                },
                context = spawn,
                clock = clock,
            ) { }
        }
        run(60)
        assertTrue(owned.size >= 4, "read at the first check and again after it, not ${owned.size} times")
        assertTrue(owned.all { it }, "$owned")
    }

    @Test
    fun `a cron schedule on an entity that left before its first check reads nothing`() {
        val courier = FakeEntity("Courier")
        var reads = 0
        val job = scope.cron(
            {
                reads++
                every("* * * * *")
            },
            context = ExecutionContext.Entity(courier),
            clock = clock,
        ) { }
        executor.remove(courier)
        executor.tickUntil { job.isCompleted }
        assertEquals(0, reads)
        assertTrue(job.isCancelled)
    }

    @Test
    fun `a cron schedule never runs because of a change, even to a time already passed in this hour`() {
        var schedule = every("30 * * * *")
        val runs = mutableListOf<Instant>()
        scope.cron({ schedule }, { ZoneOffset.UTC }, clock = clock) { runs += clock.now() }
        run(20 * 60 * 5)
        // Minute 5 of this hour has just gone: the next run is 01:05, not one now.
        schedule = every("5 * * * *")
        run(20 * 60 * 30)
        assertEquals(emptyList<Instant>(), runs)
    }
}
