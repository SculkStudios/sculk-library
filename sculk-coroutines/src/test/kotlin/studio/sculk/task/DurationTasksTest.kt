@file:OptIn(SculkExperimental::class)

package studio.sculk.task

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.toTicks
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeExecutor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class DurationTasksTest {
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }

    @Test
    fun `a span rounds up to whole ticks and is never below one`() {
        assertEquals(20, 1.seconds.toTicks())
        assertEquals(3, 120.milliseconds.toTicks())
        assertEquals(1, 1.nanoseconds.toTicks())
        assertEquals(1, Duration.ZERO.toTicks())
        assertEquals(1, (-5).seconds.toTicks())
        assertEquals(Int.MAX_VALUE, (Int.MAX_VALUE.toLong() * 50 + 1).milliseconds.toTicks())
        assertThrows<IllegalArgumentException> { Duration.INFINITE.toTicks() }
    }

    @Test
    fun `repeating with a duration runs on the period its span rounds up to`() {
        val runs = mutableListOf<Long>()
        val job = scope.repeating(every = 480.milliseconds, initialDelay = 250.milliseconds) { runs += executor.currentTick }
        executor.tick(40)
        job.cancel()
        assertEquals(listOf(5L, 15L, 25L, 35L), runs)
    }

    @Test
    fun `repeating with a duration and no initial delay first runs on the next tick, as the tick overload does`() {
        val byDuration = mutableListOf<Long>()
        val byTicks = mutableListOf<Long>()
        scope.repeating(every = 1.seconds) { byDuration += executor.currentTick }
        scope.repeating(20) { byTicks += executor.currentTick }
        executor.tick(41)
        assertEquals(listOf(1L, 21L, 41L), byDuration)
        assertEquals(byTicks, byDuration)
    }

    @Test
    fun `delayed work with a duration runs once in its context after the rounded span`() {
        val ran = mutableListOf<Long>()
        var owned = false
        scope.delayed(after = 1.seconds, context = ExecutionContext.Async) {
            ran += executor.currentTick
            owned = executor.owns(ExecutionContext.Async)
        }
        executor.tick(60)
        assertEquals(listOf(20L), ran)
        assertTrue(owned)
    }

    @Test
    fun `a debouncer with a duration waits that long after the last trigger`() {
        val ran = mutableListOf<Long>()
        val debouncer = Debouncer(scope, wait = 500.milliseconds) { ran += executor.currentTick }
        debouncer.trigger()
        executor.tick(5)
        debouncer.trigger()
        executor.tick(30)
        assertEquals(listOf(15L), ran)
    }

    @Test
    fun `a throttler with a duration drops triggers inside that interval`() {
        val clock = FakeClock()
        var runs = 0
        val throttler = Throttler(scope, interval = 1.seconds, clock = clock) { runs++ }
        assertTrue(throttler.trigger())
        clock.advanceTicks(19)
        assertFalse(throttler.trigger())
        clock.advanceTicks(1)
        assertTrue(throttler.trigger())
        executor.tick(2)
        assertEquals(2, runs)
    }

    @Test
    fun `a loop bound to an entity runs on that entity's thread each period`() {
        val steve = FakeEntity("Steve")
        val owned = mutableListOf<Boolean>()
        val job = scope.repeating(steve, every = 500.milliseconds) { owned += executor.owns(ExecutionContext.Entity(steve)) }
        executor.tick(21)
        job.cancel()
        assertEquals(listOf(true, true, true), owned)
        assertEquals(setOf<ExecutionContext>(ExecutionContext.Entity(steve)), executor.history.toSet())
    }

    @Test
    fun `a loop bound to an entity ends by itself, unreported, once the entity is removed`() {
        val zombie = FakeEntity("Zombie")
        var runs = 0
        val job = scope.repeating(zombie, periodTicks = 5) { runs++ }
        executor.tick(6)
        executor.remove(zombie)
        executor.tick(20)
        assertEquals(2, runs)
        assertTrue(job.isCancelled)
        assertEquals(0, executor.pendingCount)
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `a loop bound to an entity that throws reports the run and keeps its schedule`() {
        val steve = FakeEntity("Steve")
        var runs = 0
        scope.repeating(steve, periodTicks = 1) {
            runs++
            if (runs == 1) error("one bad run")
        }
        executor.tick(3)
        assertEquals(3, runs)
        assertEquals(listOf("one bad run"), failures.map { it.message })
    }
}
