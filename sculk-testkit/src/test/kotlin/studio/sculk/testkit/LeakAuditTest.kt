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
import studio.sculk.execution.delayTicks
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
}
