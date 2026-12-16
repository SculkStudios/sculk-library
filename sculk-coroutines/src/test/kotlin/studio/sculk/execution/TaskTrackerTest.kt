package studio.sculk.execution

import kotlinx.coroutines.Job
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkHandle
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext

class TaskTrackerTest {
    private val events = mutableListOf<String>()
    private val tracker = TaskTracker("Test executor")

    private class Submitted(val task: TaskTracker.Task, val handle: SculkHandle)

    private fun submit(name: String, repeating: Boolean = false, onCancel: () -> Unit = {}): Submitted {
        var task: TaskTracker.Task? = null
        val work = object : SculkExecutor.Work {
            override fun run() {
                events += "$name ran"
            }

            override fun retired() {
                events += "$name retired"
            }
        }
        val handle = tracker.submit(work, repeating) { started ->
            task = started
            onCancel
        }
        return Submitted(checkNotNull(task), handle)
    }

    @Test
    fun `a one-shot task runs once and is then forgotten`() {
        val save = submit("save")
        save.task.run()
        save.task.run()
        save.task.retire()
        assertEquals(listOf("save ran"), events)
        assertEquals(0, tracker.size)
    }

    @Test
    fun `a task the platform refuses is retired at once`() {
        val work = object : SculkExecutor.Work {
            override fun run() {
                events += "follow ran"
            }

            override fun retired() {
                events += "follow retired"
            }
        }
        tracker.submit(work, repeating = false) { null }
        assertEquals(listOf("follow retired"), events)
        assertEquals(0, tracker.size)
    }

    @Test
    fun `cancelling through the handle neither runs nor retires`() {
        var platformCancelled = false
        val tick = submit("tick") { platformCancelled = true }
        tick.handle.close()
        tick.task.run()
        assertEquals(emptyList<String>(), events)
        assertTrue(platformCancelled)
    }

    @Test
    fun `shutdown retires pending work instead of dropping it, and refuses new work`() {
        var cancelled = 0
        submit("a") { cancelled++ }
        submit("b", repeating = true) { cancelled++ }
        tracker.shutdown()
        assertEquals(listOf("a retired", "b retired"), events.sorted())
        assertEquals(2, cancelled)
        assertThrows<IllegalStateException> { submit("c") }
    }

    @Test
    fun `a shutdown racing a submission still cancels the platform task and retires it once`() {
        var platformCancelled = 0
        val work = object : SculkExecutor.Work {
            override fun run() {
                events += "pulse ran"
            }

            override fun retired() {
                events += "pulse retired"
            }
        }
        val cancel: () -> Unit = { platformCancelled++ }
        tracker.submit(work, repeating = true) {
            tracker.shutdown()
            cancel
        }
        assertEquals(1, platformCancelled)
        assertEquals(listOf("pulse retired"), events)
        assertEquals(0, tracker.size)
    }

    @Test
    fun `a coroutine whose dispatch is refused during a shutdown resumes once, whichever of the two comes first`() {
        assertEquals(1, resumes(shutdownFirst = true), "the shutdown retired the work, then the platform refused it")
        assertEquals(1, resumes(shutdownFirst = false), "the platform refused the work, then the executor shut down")
    }

    @Test
    fun `a refusal after a shutdown retired the work is not reported again, while any other error still is`() {
        val work = object : SculkExecutor.Work {
            override fun run() = Unit

            override fun retired() {
                events += "retired"
            }
        }
        val closing = TaskTracker("Closing executor")
        closing.submit(work, repeating = false) {
            closing.shutdown()
            throw IllegalStateException("plugin disabled")
        }
        assertEquals(listOf("retired"), events)
        val broken = TaskTracker("Broken executor")
        assertThrows<IllegalArgumentException> {
            broken.submit(work, repeating = false) {
                broken.shutdown()
                throw IllegalArgumentException("not a Paper entity")
            }
        }
    }

    /** How often a coroutine's block runs when the platform refuses its dispatch just after or just before a shutdown. */
    private fun resumes(shutdownFirst: Boolean): Int {
        val tracker = TaskTracker("Closing executor")
        val executor = object : SculkExecutor by FakeExecutor() {
            override fun schedule(context: ExecutionContext, delayTicks: Int, work: SculkExecutor.Work): SculkHandle =
                tracker.submit(work, repeating = false, context) {
                    if (shutdownFirst) tracker.shutdown()
                    throw IllegalStateException("plugin disabled")
                }
        }
        val runs = AtomicInteger()
        ContextDispatcher(executor, ExecutionContext.Global).dispatch(Job(), Runnable { runs.incrementAndGet() })
        if (!shutdownFirst) tracker.shutdown()
        // Abandoned work runs one at a time in order, so once this has run every earlier resume has too.
        val settled = CountDownLatch(1)
        ContextDispatcher.ABANDONED.dispatch(EmptyCoroutineContext, Runnable(settled::countDown))
        assertTrue(settled.await(10, TimeUnit.SECONDS))
        return runs.get()
    }

    @Test
    fun `a repeating task keeps running until it is claimed`() {
        val pulse = submit("pulse", repeating = true)
        pulse.task.run()
        pulse.task.run()
        pulse.handle.close()
        pulse.task.run()
        assertEquals(listOf("pulse ran", "pulse ran"), events)
    }

    @Test
    fun `a shutdown as the last task ends by itself still finishes`() {
        repeat(5_000) {
            val tracker = TaskTracker("Closing executor")
            val work = object : SculkExecutor.Work {
                override fun run() = Unit
            }
            val last = tracker.submit(work, repeating = false) { {} }
            val start = CyclicBarrier(2)
            val ending = CompletableFuture.runAsync {
                start.await()
                last.close()
            }
            start.await()
            tracker.shutdown()
            ending.get(10, TimeUnit.SECONDS)
            assertEquals(0, tracker.size)
        }
    }
}
