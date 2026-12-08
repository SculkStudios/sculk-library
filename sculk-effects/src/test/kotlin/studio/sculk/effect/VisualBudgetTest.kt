package studio.sculk.effect

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.testkit.FakeClock
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** The visual budget: how much each player gets, how it refills, and that a big frame thins rather than vanishes. */
class VisualBudgetTest {
    private val clock = FakeClock()
    private val alex = UUID.randomUUID()
    private val sam = UUID.randomUUID()

    @Test
    fun `a player starts with a full burst and then gets what refills`() {
        val ledger = BudgetLedger(VisualBudget(particlesPerTick = 10, burstTicks = 3), clock)
        assertEquals(30, ledger.take(alex, 100, 1))
        assertEquals(0, ledger.take(alex, 100, 1))
        clock.advanceTicks(1)
        assertEquals(10, ledger.take(alex, 100, 1))
    }

    @Test
    fun `a frame that fits is sent whole and costs what it sent`() {
        val ledger = BudgetLedger(VisualBudget(particlesPerTick = 10, burstTicks = 3), clock)
        assertEquals(12, ledger.take(alex, 12, 1))
        assertEquals(18, ledger.remaining(alex))
    }

    @Test
    fun `each point costs its particle count`() {
        val ledger = BudgetLedger(VisualBudget(particlesPerTick = 10, burstTicks = 1), clock)
        assertEquals(3, ledger.take(alex, 100, 3))
        // 1 particle is left, too little for another point of 3.
        assertEquals(0, ledger.take(alex, 100, 3))
        assertEquals(1, ledger.remaining(alex))
    }

    @Test
    fun `quiet time saves up no more than the burst`() {
        val ledger = BudgetLedger(VisualBudget(particlesPerTick = 10, burstTicks = 2), clock)
        ledger.take(alex, 20, 1)
        clock.advance(5.minutes)
        assertEquals(20, ledger.take(alex, 1000, 1))
    }

    @Test
    fun `a lagging server lets no more through per second than its rate`() {
        val ledger = BudgetLedger(VisualBudget(particlesPerTick = 10, burstTicks = 1), clock)
        ledger.take(alex, 10, 1)
        var sent = 0
        // Ten ticks of 100 ms each: a server at 10 TPS for one second.
        repeat(10) {
            clock.advance(100.milliseconds)
            sent += ledger.take(alex, 1000, 1)
        }
        assertEquals(100, sent)
    }

    @Test
    fun `players have separate allowances and a player who left starts afresh`() {
        val ledger = BudgetLedger(VisualBudget(particlesPerTick = 5, burstTicks = 1), clock)
        assertEquals(5, ledger.take(alex, 50, 1))
        assertEquals(5, ledger.take(sam, 50, 1))
        ledger.forget(alex)
        assertEquals(5, ledger.take(alex, 50, 1))
    }

    @Test
    fun `an unlimited budget never thins`() {
        val ledger = BudgetLedger(VisualBudget.UNLIMITED, clock)
        repeat(3) { assertEquals(100_000, ledger.take(alex, 100_000, 50)) }
        assertEquals(Long.MAX_VALUE, ledger.remaining(alex))
    }

    @Test
    fun `a budget allows at least one particle a tick`() {
        assertThrows<IllegalArgumentException> { VisualBudget(0) }
        assertThrows<IllegalArgumentException> { VisualBudget(10, 0) }
        assertEquals(1024L, VisualBudget.DEFAULT.capacity)
    }
}
