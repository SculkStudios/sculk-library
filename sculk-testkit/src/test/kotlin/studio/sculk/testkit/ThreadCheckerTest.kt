@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.ThreadChecker
import studio.sculk.execution.WorldKey
import studio.sculk.execution.WrongContextException
import studio.sculk.execution.withAsync
import studio.sculk.execution.withEntity
import studio.sculk.execution.withGlobal

class ThreadCheckerTest {
    private val player = FakeEntity("Player Steve")

    @Test
    fun `a guarded call from the wrong thread names the operation, the call site and the fix`() {
        val runtime = FakeRuntime(platform = FakeRuntime.folia())
        val failure = runtime.executor.run {
            withAsync {
                assertThrows<WrongContextException> { runtime.threads.require(ExecutionContext.Entity(player), "heal the player") }
            }
        }
        val message = checkNotNull(failure.message)
        assertTrue(message.startsWith("heal the player needs Entity(Player Steve)"), message)
        assertTrue("ThreadCheckerTest" in message, "the call site is the test, not Sculk: $message")
        assertTrue(message.endsWith("Wrap it in withEntity(entity) { }, the thread that owns Player Steve."), message)
        assertEquals(1, runtime.threads.violations.size)
    }

    @Test
    fun `a guarded call from the owning thread passes and records nothing`() {
        val runtime = FakeRuntime(platform = FakeRuntime.folia())
        runtime.executor.run {
            withEntity(player) { runtime.threads.require(ExecutionContext.Entity(player), "heal the player") }
            withGlobal { runtime.threads.require(ExecutionContext.Global, "change the weather") }
        }
        assertTrue(runtime.threads.violations.isEmpty())
    }

    @Test
    fun `on Folia a region thread does not own the global region`() {
        val runtime = FakeRuntime(platform = FakeRuntime.folia())
        val region = ExecutionContext.Region(WorldKey("minecraft:overworld"), 0, 0)
        val failure = runtime.executor.run {
            studio.sculk.execution.withExecutionContext(region) {
                assertThrows<WrongContextException> { runtime.threads.require(ExecutionContext.Global, "change the weather") }
            }
        }
        assertTrue(checkNotNull(failure.message).endsWith("Wrap it in withGlobal { }."))
    }

    @Test
    fun `with development mode off the checker never throws`() {
        val runtime = FakeRuntime(developmentMode = false)
        runtime.executor.run { withAsync { runtime.threads.require(ExecutionContext.Global, "change the weather") } }
        assertTrue(runtime.threads.violations.isEmpty())
    }

    @Test
    fun `the record keeps only the newest violations`() {
        val checker = ThreadChecker(FakeExecutor(), enabled = true)
        repeat(ThreadChecker.RECORDED + 5) { index ->
            assertThrows<WrongContextException> { checker.require(ExecutionContext.Global, "call $index") }
        }
        assertEquals(ThreadChecker.RECORDED, checker.violations.size)
        assertEquals("call 5", checker.violations.first().operation)
    }
}
