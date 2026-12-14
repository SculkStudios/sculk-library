package studio.sculk.vault

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.economy.UndeliveredPurchase
import studio.sculk.economy.purchase
import studio.sculk.execution.withGlobal
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeExecutor
import studio.sculk.vault.testing.FakeEconomy
import java.math.BigDecimal
import java.util.UUID

class PurchaseTest {
    private val executor = FakeExecutor()
    private val buyer = FakeEntity("Player Alex")
    private val economy = FakeEconomy().apply { open(buyer.id, balances = mapOf("coins" to BigDecimal("10"))) }
    private val price = BigDecimal("4")

    private fun balance(): BigDecimal? = economy.snapshot()[buyer.id]

    @Test
    fun `a purchase takes the price and returns what was delivered on the buyer's thread`() {
        val result = executor.run { economy.toBalance().purchase(buyer.id, buyer, price) { "sword" } }
        assertEquals(SculkResult.success("sword"), result)
        assertEquals(BigDecimal("6"), balance())
    }

    @Test
    fun `a refused withdrawal delivers nothing`() {
        var delivered = false
        val result = executor.run { economy.toBalance().purchase(buyer.id, buyer, BigDecimal("40")) { delivered = true } }
        assertInstanceOf(EconomyFailure::class.java, result)
        assertFalse(delivered)
        assertEquals(BigDecimal("10"), balance())
    }

    @Test
    fun `a buyer who is gone before delivery gets the price back`() {
        executor.remove(buyer)
        var delivered = false
        val result = executor.run { economy.toBalance().purchase(buyer.id, buyer, price) { delivered = true } }
        assertTrue((result as UndeliveredPurchase<*>).refunded, result.message)
        assertFalse(delivered)
        assertEquals(BigDecimal("10"), balance())
    }

    @Test
    fun `a delivery that throws refunds the price and carries the cause`() {
        val result = executor.run { economy.toBalance().purchase<BigDecimal, Unit>(buyer.id, buyer, price) { error("inventory full") } }
        val failure = result as UndeliveredPurchase<*>
        assertTrue(failure.refunded)
        // Coroutines may recreate an exception as it crosses a dispatch, so the cause is compared by type and message.
        assertInstanceOf(IllegalStateException::class.java, failure.cause)
        assertEquals("inventory full", failure.cause?.message)
        assertEquals(BigDecimal("10"), balance())
    }

    @Test
    fun `a purchase cancelled while the withdrawal runs gets the price back`() {
        val cancelling = CancellingEconomy(economy)
        var delivered = false
        executor.run {
            val buying = launch(start = CoroutineStart.LAZY) {
                withGlobal { cancelling.toBalance().purchase(buyer.id, buyer, price) { delivered = true } }
            }
            cancelling.buyer = buying
            buying.join()
        }
        assertFalse(delivered)
        assertEquals(BigDecimal("10"), balance())
    }

    @Test
    fun `an economy as a balance moves money in the currency it was given`() {
        val gems = FakeEconomy(listOf("coins", "gems")).apply { open(buyer.id, balances = mapOf("gems" to BigDecimal("10"))) }
        val balance = gems.toBalance("gems")
        val result = executor.run { balance.purchase(buyer.id, buyer, price) { "gem sword" } }
        assertEquals(SculkResult.success("gem sword"), result)
        assertEquals(BigDecimal("6"), gems.snapshot("gems")[buyer.id])
        assertEquals(BigDecimal.ZERO, gems.snapshot("coins")[buyer.id])
    }

    /** Withdraws as the real economy does, without cancellation, and cancels the buyer while doing it. */
    private class CancellingEconomy(private val ledger: FakeEconomy) : Economy by ledger {
        var buyer: Job? = null

        override suspend fun withdraw(account: UUID, amount: BigDecimal, currency: String?): SculkResult<BigDecimal?> =
            withContext(NonCancellable) {
                ledger.withdraw(account, amount, currency).also { buyer?.cancel() }
            }
    }
}
