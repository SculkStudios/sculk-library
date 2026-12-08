package studio.sculk.packet

import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.lincheck.checkInterleavings
import studio.sculk.lincheck.checkModel
import studio.sculk.lincheck.checkStress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ClickBudgetLincheckTest {
    private val budget = ClickBudget(0)

    init {
        // Two tokens left, so a scenario reaches the dropped path, not only a full bucket.
        repeat(ClickBudget.CAPACITY - 2) { budget.take(0) }
    }

    /** A click at [millis] after the budget was made, and what became of it; a backend may report clicks slightly out of order. */
    @Operation
    fun take(@Param(gen = IntGen::class, conf = "0:60") millis: Int): String = budget.take(millis * 1_000_000L).name

    @Test
    fun `clicks from many threads behave as some order of them taken one at a time`() = checkModel(this::class)

    @Test
    fun `clicks under real thread contention behave as some order of them taken one at a time`() = checkStress(this::class)

    @Test
    fun `racing clicks at one instant never take more than the bucket holds`() = checkInterleavings {
        val budget = ClickBudget(0)
        repeat(ClickBudget.CAPACITY - 1) { budget.take(0) }
        val taken = AtomicInteger()
        val clickers = List(3) { thread { if (budget.take(0) == ClickBudget.Outcome.TAKEN) taken.incrementAndGet() } }
        clickers.forEach(Thread::join)
        assertEquals(1, taken.get())
    }
}
