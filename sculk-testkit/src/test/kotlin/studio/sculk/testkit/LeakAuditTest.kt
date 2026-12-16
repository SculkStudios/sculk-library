@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.task.repeating

class LeakAuditTest {
    private val nothing = object : SculkExecutor.Work {
        override fun run() = Unit
    }

    private fun started() = FakeRuntime().also { it.start() }

    @Test
    fun `a runtime whose work all ended with its scope is clean`() {
        val runtime = started()
        runtime.scope.launch { awaitCancellation() }
        runtime.scope.child("session").launch { delayTicks(100) }
        runtime.scope.resources.own(SculkHandle {})
        runtime.assertClean()
    }

    @Test
    fun `a task scheduled outside every scope is reported with where it was scheduled`() {
        val runtime = started()
        runtime.executor.scheduleRepeating(ExecutionContext.Global, 1, 20, nothing)
        val failure = assertThrows<AssertionError> { runtime.assertClean() }
        val message = checkNotNull(failure.message)
        assertTrue("a task is still pending: repeating in Global from studio.sculk.testkit.LeakAuditTest" in message, message)
    }

    @Test
    fun `a coroutine that refuses to stop is reported`() {
        val runtime = started()
        runtime.scope.launch { withContext(NonCancellable) { awaitCancellation() } }
        runtime.executor.tick()
        val failure = assertThrows<AssertionError> { runtime.assertClean() }
        assertTrue("coroutines of TestPlugin are still running" in checkNotNull(failure.message), failure.message)
    }

    @Test
    fun `a coroutine that waits for ticks a stopping server never gives is reported`() {
        val runtime = started()
        runtime.scope.launch { withContext(NonCancellable) { delayTicks(1_000) } }
        runtime.executor.tick()
        val failure = assertThrows<AssertionError> { runtime.assertClean() }
        assertTrue("a task is still pending: once in Global" in checkNotNull(failure.message), failure.message)
    }

    @Test
    fun `a task due on the next tick is reported without being run`() {
        val runtime = started()
        var ran = false
        runtime.executor.schedule(
            ExecutionContext.Global,
            1,
            object : SculkExecutor.Work {
                override fun run() {
                    ran = true
                }
            },
        )
        val failure = assertThrows<AssertionError> { runtime.assertClean() }
        assertTrue("a task is still pending: once in Global from" in checkNotNull(failure.message), failure.message)
        assertFalse(ran)
    }

    @Test
    fun `a coroutine the close cancelled before its first tick is no leak`() {
        val runtime = started()
        runtime.scope.launch { awaitCancellation() }
        runtime.scope.child("session").launch(Dispatchers.Default) { awaitCancellation() }
        runtime.scope.repeating(periodTicks = 1) {}
        runtime.assertClean()
    }

    @Test
    fun `an audit passes when a closed session left nothing behind`() {
        val runtime = started()
        val audit = runtime.leakAudit()
        val session = runtime.scope.child("session")
        session.repeating(periodTicks = 1) {}
        runtime.executor.tick(3)
        session.close()
        audit.assertClean()
    }

    @Test
    fun `an audit names a scope opened since and never closed`() {
        val runtime = started()
        val audit = runtime.leakAudit()
        runtime.scope.child("round")
        val failure = assertThrows<AssertionError> { audit.assertClean() }
        assertTrue("scope TestPlugin/round is still open" in checkNotNull(failure.message), failure.message)
    }

    @Test
    fun `inspect reports scopes, their coroutines and pending tasks`() {
        val runtime = started()
        val session = runtime.scope.child("session")
        session.launch { awaitCancellation() }
        runtime.executor.tick()
        val live = runtime.inspect()
        assertEquals(listOf("TestPlugin", "TestPlugin/session"), live.scopes.all().map { it.name })
        assertEquals(1, live.scopes.children.single().coroutines)
        assertTrue(live.describe().first().startsWith("2 scopes, 1 coroutines"), live.describe().first())
        session.close()
        runtime.executor.tick()
        assertEquals(listOf("TestPlugin"), runtime.inspect().scopes.all().map { it.name }, "a closed child is no longer listed")
    }

    /** Counts how often it ran and was retired. */
    private class Counted : SculkExecutor.Work {
        var runs = 0
        var retirements = 0

        override fun run() {
            runs++
        }

        override fun retired() {
            retirements++
        }
    }

    @Test
    fun `a task due on the next tick never runs while the plugin's saves do, and is reported`() {
        val runtime = started()
        var saved = false
        runtime.scope.onClose {
            delayTicks(5)
            saved = true
        }
        val stray = Counted()
        runtime.executor.schedule(ExecutionContext.Global, 1, stray)
        val failure = assertThrows<AssertionError> { runtime.assertClean() }
        assertTrue("a task is still pending: once in Global from" in checkNotNull(failure.message), failure.message)
        assertTrue(saved)
        assertEquals(0 to 1, stray.runs to stray.retirements)
    }

    @Test
    fun `a task scheduled while the runtime is stopping is reported`() {
        val runtime = started()
        val stray = Counted()
        runtime.lifecycle.on(LifecyclePhase.STOPPING) { runtime.executor.schedule(ExecutionContext.Global, 1, stray) }
        val failure = assertThrows<AssertionError> { runtime.assertClean() }
        assertTrue("a task is still pending: once in Global from" in checkNotNull(failure.message), failure.message)
        assertEquals(0 to 1, stray.runs to stray.retirements)
    }

    @Test
    fun `a blocking close leaves the delay of every game task as it was`() {
        val executor = FakeExecutor()
        val task = Counted()
        executor.schedule(ExecutionContext.Global, 3, task)
        val scope = SculkScope.root("other plugin", executor) { throw AssertionError(it) }
        scope.onClose { delayTicks(20) }
        scope.close()
        executor.tick(2)
        assertEquals(0, task.runs)
        executor.tick()
        assertEquals(1, task.runs)
    }

    @Test
    fun `a plugin closed from a tick, by its own coroutine or a task, still saves before it stops`() {
        for (ownCoroutine in listOf(true, false)) {
            val runtime = started()
            var saved = false
            runtime.scope.onClose {
                delayTicks(5)
                saved = true
            }
            if (ownCoroutine) {
                runtime.scope.launch { runtime.close() }
            } else {
                val disable = object : SculkExecutor.Work {
                    override fun run() = runtime.close()
                }
                runtime.executor.schedule(ExecutionContext.Global, 1, disable)
            }
            runtime.executor.tick()
            assertTrue(saved)
            assertTrue(runtime.lifecycle.hasReached(LifecyclePhase.STOPPED))
            assertEquals(emptyList<RecordingLog.Entry>(), runtime.logged.entries.filter { it.level != RecordingLog.Level.INFO })
            runtime.assertClean()
        }
    }
}
