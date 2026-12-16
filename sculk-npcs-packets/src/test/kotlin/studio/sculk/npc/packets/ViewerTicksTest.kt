package studio.sculk.npc.packets

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkHandle
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeRuntime

/** A viewer's task ends with their stay or with the NPCs, whichever comes first, also in the middle of starting. */
class ViewerTicksTest {
    private val runtime = FakeRuntime().apply { start() }
    private val works = mutableListOf<SculkExecutor.Work>()

    // Runs once the server has the task and before anybody has its handle.
    private var onScheduled: () -> Unit = {}
    private val executor = object : SculkExecutor by runtime.executor {
        override fun scheduleRepeating(
            context: ExecutionContext,
            delayTicks: Int,
            periodTicks: Int,
            work: SculkExecutor.Work,
        ): SculkHandle {
            works += work
            return runtime.executor.scheduleRepeating(context, delayTicks, periodTicks, work).also { onScheduled() }
        }
    }
    private val ticks = ViewerTicks { executor }
    private val steve = FakeEntity("Player Steve")
    private val ran = mutableListOf<Long>()

    @AfterEach
    fun close() = runtime.close()

    private fun start() = ticks.start(steve, 1) { ran += it }

    @Test
    fun `a task started while its viewer leaves or the NPCs close never runs`() {
        for (end in listOf({ ticks.stop(steve.id) }, ticks::close)) {
            onScheduled = end
            start()
            assertFalse(ticks.has(steve.id))
            runtime.executor.tick(2)
            assertEquals(0, runtime.executor.pendingCount)
        }
        onScheduled = {}
        start()
        runtime.executor.tick(2)
        assertEquals(emptyList<Long>(), ran)
        assertFalse(ticks.has(steve.id), "once closed it takes no viewer")
    }

    @Test
    fun `a task retired after its viewer rejoined leaves the new one alone`() {
        start()
        start()
        works.first().retired()
        assertTrue(ticks.has(steve.id))
        runtime.executor.tick(2)
        assertEquals(listOf(0L, 1L), ran, "only the newest task runs")
        ticks.stop(steve.id)
        runtime.executor.tick(2)
        assertEquals(2, ran.size)
    }

    @Test
    fun `a viewer who is gone or a server that stops leaves no session behind`() {
        start()
        runtime.executor.remove(steve)
        assertFalse(ticks.has(steve.id))
        runtime.executor.shutdown()
        ticks.start(FakeEntity("Player Alex"), 1) {}
        assertEquals(1, works.size - 1)
        assertFalse(ticks.has(steve.id))
    }
}
