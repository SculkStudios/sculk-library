package studio.sculk.velocity

import kotlinx.coroutines.awaitCancellation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.atomic.AtomicInteger

class ScopedHandlersTest {
    private val executor = FakeExecutor(FakeExecutor.ThreadModel.PROXY)
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("velocity-test", executor) { failures += it }
    private val resumes = AtomicInteger()

    @Test
    fun `a handler that finishes resumes the event once, after it ran`() {
        var ran = false
        launchThenResume(scope, resumes::incrementAndGet) { ran = true }
        assertEquals(0, resumes.get())
        executor.tick()
        assertEquals(true, ran)
        assertEquals(1, resumes.get())
    }

    @Test
    fun `a handler that fails still resumes the event once`() {
        launchThenResume(scope, resumes::incrementAndGet) { error("handler bug") }
        executor.tick()
        assertEquals(1, resumes.get())
        assertEquals(1, failures.size)
    }

    @Test
    fun `a scope that closes before the handler starts resumes the event once and never runs the handler`() {
        var ran = false
        launchThenResume(scope, resumes::incrementAndGet) { ran = true }
        scope.close()
        executor.tick()
        assertFalse(ran)
        assertEquals(1, resumes.get())
    }

    @Test
    fun `a scope that closes while the handler waits cancels it and resumes the event once`() {
        var cancelled = false
        launchThenResume(scope, resumes::incrementAndGet) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        executor.tick()
        assertEquals(0, resumes.get())
        scope.close()
        executor.tickUntil { resumes.get() > 0 }
        assertEquals(true, cancelled)
        assertEquals(1, resumes.get())
    }

    @Test
    fun `an event that fires after the scope closed is resumed at once`() {
        scope.close()
        var ran = false
        launchThenResume(scope, resumes::incrementAndGet) { ran = true }
        assertFalse(ran)
        assertEquals(1, resumes.get())
    }
}
