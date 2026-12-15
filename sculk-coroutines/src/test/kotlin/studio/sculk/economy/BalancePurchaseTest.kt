package studio.sculk.economy

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.withEntity
import studio.sculk.execution.withGlobal
import studio.sculk.testkit.FakeBalance
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeExecutor
import java.util.UUID

@OptIn(SculkExperimental::class)
class BalancePurchaseTest {
    private val executor = FakeExecutor()
    private val buyer = FakeEntity("Player Alex")
    private val points = FakeBalance.longs().apply { set(buyer.id, 50L) }

    @Test
    fun `a purchase takes the price and returns what was delivered on the holder's thread`() {
        val result = executor.run { points.purchase(buyer.id, buyer, 30L) { "crate key" } }
        assertEquals(SculkResult.success("crate key"), result)
        assertEquals(20L, points[buyer.id])
    }

    @Test
    fun `a balance that cannot cover the price delivers nothing and says how much it held`() {
        var delivered = false
        val result = executor.run { points.purchase(buyer.id, buyer, 80L) { delivered = true } }
        val refused = assertInstanceOf(InsufficientFunds::class.java, result)
        assertEquals(50L, refused.available)
        assertFalse(delivered)
        assertEquals(50L, points[buyer.id])
    }

    @Test
    fun `a holder who is gone before delivery gets the price back`() {
        executor.remove(buyer)
        var delivered = false
        val result = executor.run { points.purchase(buyer.id, buyer, 30L) { delivered = true } }
        val failure = assertInstanceOf(UndeliveredPurchase::class.java, result)
        assertTrue(failure.refunded, failure.message)
        assertFalse(delivered)
        assertEquals(50L, points[buyer.id])
    }

    @Test
    fun `a delivery that throws refunds the price and carries the cause`() {
        val result = executor.run { points.purchase<Long, Unit>(buyer.id, buyer, 30L) { error("inventory full") } }
        val failure = assertInstanceOf(UndeliveredPurchase::class.java, result)
        assertTrue(failure.refunded)
        // Coroutines may recreate an exception as it crosses a dispatch, so the cause is compared by type and message.
        assertInstanceOf(IllegalStateException::class.java, failure.cause)
        assertEquals("inventory full", failure.cause?.message)
        assertEquals(50L, points[buyer.id])
    }

    @Test
    fun `a purchase cancelled while the withdrawal runs gets the price back`() {
        val cancelling = CancellingBalance(points)
        var delivered = false
        executor.run {
            val buying = launch(start = CoroutineStart.LAZY) {
                withGlobal { cancelling.purchase(buyer.id, buyer, 30L) { delivered = true } }
            }
            cancelling.buyer = buying
            buying.join()
        }
        assertFalse(delivered)
        assertEquals(50L, points[buyer.id])
    }

    @Test
    fun `a refund the balance refuses is reported and leaves the account charged`() {
        val refused = SculkFailure.OperationFailed("deposit", IllegalStateException("database down"))
        points.faults.failNext(refused, matching = "deposit")
        val result = executor.run { points.purchase<Long, Unit>(buyer.id, buyer, 30L) { error("inventory full") } }
        val failure = assertInstanceOf(UndeliveredPurchase::class.java, result)
        assertFalse(failure.refunded)
        assertSame(refused, failure.refund)
        assertTrue("refund failed" in failure.message, failure.message)
        assertEquals(20L, points[buyer.id])
    }

    @Test
    fun `the fake balance refuses a non-positive amount and faults it cannot model`() {
        val result = executor.run { points.withdraw(buyer.id, 0L) }
        assertInstanceOf(SculkFailure.InvalidInput::class.java, result)
        assertThrows(IllegalArgumentException::class.java) { points.faults.timeOutNext() }
        assertThrows(IllegalArgumentException::class.java) { points.faults.dropNext() }
        assertEquals(0, points.faults.pending)
    }

    @Test
    fun `a withdrawal whose caller loses its thread is still known, so a buyer who left gets the price back`() {
        val leaving = LeavingBalance(points) { executor.remove(buyer) }
        var delivered = false
        executor.run {
            launch { withEntity(buyer) { leaving.purchase(buyer.id, buyer, 30L) { delivered = true } } }.join()
        }
        assertFalse(delivered)
        assertEquals(50L, points[buyer.id], "the price taken as the buyer left went back")
    }

    /** Runs [whileWithdrawing] after the withdrawal, as a buyer who quits while the ledger writes. */
    private class LeavingBalance(private val ledger: FakeBalance<Long>, private val whileWithdrawing: () -> Unit) :
        Balance<Long> by ledger {
        override suspend fun withdraw(account: UUID, amount: Long): SculkResult<Long?> =
            ledger.withdraw(account, amount).also { whileWithdrawing() }
    }

    /** Withdraws without cancellation, as a real ledger's write does, and cancels the buyer while doing it. */
    private class CancellingBalance(private val ledger: FakeBalance<Long>) : Balance<Long> by ledger {
        var buyer: Job? = null

        override suspend fun withdraw(account: UUID, amount: Long): SculkResult<Long?> = withContext(NonCancellable) {
            ledger.withdraw(account, amount).also { buyer?.cancel() }
        }
    }
}
