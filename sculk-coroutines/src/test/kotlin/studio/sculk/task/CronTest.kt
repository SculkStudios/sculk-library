package studio.sculk.task

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.toKotlinDuration

@OptIn(SculkExperimental::class)
class CronTest {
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
    fun `a cron schedule runs at its times when the fake clock and executor advance together`() {
        val runs = mutableListOf<Instant>()
        scope.cron(every("* * * * *"), ZoneOffset.UTC, clock = clock) { runs += clock.now() }
        run(20 * 140)
        assertEquals(listOf("2026-01-01T00:01:00Z", "2026-01-01T00:02:00Z"), runs.map { it.toString() })
    }

    @Test
    fun `a lagging server runs the schedule within a second's worth of ticks of its time`() {
        val runs = mutableListOf<Instant>()
        scope.cron(every("* * * * *"), ZoneOffset.UTC, clock = clock) { runs += clock.now() }
        // Ticks that each take half a second of wall time: the server runs at a tenth of its speed.
        repeat(80) {
            clock.advance(500.milliseconds)
            executor.tick()
        }
        assertEquals(1, runs.size)
        val late = Duration.between(Instant.parse("2026-01-01T00:01:00Z"), runs.single())
        assertTrue(!late.isNegative && late <= Duration.ofSeconds(10), "ran $late late")
    }

    @Test
    fun `a cron run that throws is reported and the schedule continues`() {
        var runs = 0
        scope.cron(every("* * * * *"), ZoneOffset.UTC, clock = clock) {
            runs++
            if (runs == 1) error("one bad run")
        }
        run(20 * 140)
        assertEquals(2, runs)
        assertEquals(listOf("one bad run"), failures.map { it.message })
    }

    @Test
    fun `a schedule whose next run is more than five years away waits for it, read once or at every check`() {
        // 1 February is next a Sunday in 2032.
        clock.advance(between(clock.now(), "2026-02-01T00:00:00Z"))
        val distant = every("0 0 */31 feb */7")
        val runs = mutableListOf<String>()
        scope.cron(distant, ZoneOffset.UTC, clock = clock) { runs += "fixed ${clock.now()}" }
        scope.cron({ distant }, { ZoneOffset.UTC }, clock = clock) { runs += "reloadable ${clock.now()}" }
        run(40)
        assertEquals(emptyList<Throwable>(), failures)
        clock.advance(between(clock.now(), "2031-12-31T23:59:59Z"))
        run(40)
        assertEquals(emptyList<String>(), runs)
        clock.advance(between(clock.now(), "2032-02-01T00:00:00Z"))
        executor.tick(20)
        assertEquals(listOf("fixed 2032-02-01T00:00:00Z", "reloadable 2032-02-01T00:00:00Z"), runs.sorted())
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `a schedule waiting for a distant date takes up a nearer one when it is reloaded`() {
        clock.advance(between(clock.now(), "2026-02-01T00:00:00Z"))
        var expression = every("0 0 */31 feb */7")
        var runs = 0
        scope.cron({ expression }, { ZoneOffset.UTC }, clock = clock) { runs++ }
        run(40)
        expression = every("* * * * *")
        run(20 * 61)
        assertEquals(1, runs)
    }

    private fun between(from: Instant, to: String) = Duration.between(from, Instant.parse(to)).toKotlinDuration()
}
