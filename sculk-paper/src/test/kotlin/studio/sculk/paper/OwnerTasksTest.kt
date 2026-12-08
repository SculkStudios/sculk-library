package studio.sculk.paper

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.ExecutionContext
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.RecordingLog

class OwnerTasksTest {
    private val executor = FakeExecutor()
    private val log = RecordingLog()
    private val tasks = OwnerTasks(executor, log, "test", stopping = { false })
    private val steve = ExecutionContext.Entity(FakeEntity("Steve"))
    private val ran = mutableListOf<String>()

    private fun hop(context: ExecutionContext, delay: Long = 0, name: String = "ran") =
        tasks.on(context, delay, refused = { ran += "refused" }, settled = { ran += "settled" }) { ran += name }

    @Test
    fun `work for a context this thread does not own waits for the owner's tick and is tracked until then`() {
        hop(steve)
        assertEquals(emptyList<String>(), ran)
        assertEquals(1, executor.pendingCount)
        executor.tick()
        assertEquals(listOf("ran", "settled"), ran)
        assertEquals(listOf<ExecutionContext>(steve), executor.history)
    }

    @Test
    fun `cleanup handed over while the runtime closes is not retired by the close and still reaches its owner`() {
        val untracked = mutableListOf<studio.sculk.execution.SculkExecutor.Work>()
        var closing = false
        val closingTasks =
            OwnerTasks(executor, log, "test", stopping = { false }, closing = { closing }) { _, _, work -> untracked += work }
        closing = true
        closingTasks.on(steve, 0, refused = { ran += "refused" }, settled = { ran += "settled" }) { ran += "closed the menu" }
        assertEquals(0, executor.pendingCount, "the runtime's executor never sees it, so its shutdown cannot retire it")
        executor.shutdown()
        untracked.single().run()
        assertEquals(listOf("closed the menu", "settled"), ran)
    }

    @Test
    fun `work on the owner's thread runs at once unless it asked to wait`() {
        executor.schedule(
            steve,
            0,
            object : studio.sculk.execution.SculkExecutor.Work {
                override fun run() {
                    hop(steve, name = "now")
                    hop(steve, delay = 1, name = "later")
                }
            },
        )
        executor.tick()
        assertEquals(listOf("now", "settled"), ran)
        executor.tick()
        assertEquals(listOf("now", "settled", "later", "settled"), ran)
    }

    @Test
    fun `work for an entity that left settles without running`() {
        hop(steve)
        executor.remove(steve.entity)
        executor.tick()
        assertEquals(listOf("settled"), ran)
    }

    @Test
    fun `work pending when the runtime closes is retired and settles once`() {
        hop(steve)
        executor.shutdown()
        assertEquals(listOf("settled"), ran)
        assertEquals(0, executor.pendingCount)
    }

    @Test
    fun `a refused hop runs the refusal here, settles, and is logged once however often it happens`() {
        executor.shutdown()
        hop(steve)
        hop(ExecutionContext.Global)
        assertEquals(listOf("refused", "settled", "refused", "settled"), ran)
        assertEquals(1, log.entries.count { it.level == RecordingLog.Level.WARN }, log.entries.toString())
    }

    @Test
    fun `while the server stops work runs here, since nothing scheduled would run`() {
        val stopping = OwnerTasks(executor, log, "test", stopping = { true })
        stopping.on(steve, 0, refused = {}, settled = { ran += "settled" }) { ran += "ran" }
        assertEquals(listOf("ran", "settled"), ran)
        assertEquals(0, executor.pendingCount)
    }

    @Test
    fun `scheduled work that throws is logged and still settles`() {
        tasks.on(steve, 0, refused = {}, settled = { ran += "settled" }) { error("boom") }
        executor.tick()
        assertEquals(listOf("settled"), ran)
        assertTrue(log.errors.single().message.contains("failed"), log.errors.toString())
    }
}
