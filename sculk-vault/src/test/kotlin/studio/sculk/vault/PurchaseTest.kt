package studio.sculk.vault

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeExecutor
import studio.sculk.vault.testing.FakeEconomy
import java.math.BigDecimal

class PurchaseTest {
    private val executor = FakeExecutor()
    private val buyer = FakeEntity("Player Alex")
    private val economy = FakeEconomy().apply { open(buyer.id, balances = mapOf("coins" to BigDecimal("10"))) }
    private val price = BigDecimal("4")

    private fun balance(): BigDecimal? = economy.snapshot()[buyer.id]

    @Test
    fun `a purchase takes the price and returns what was delivered on the buyer's thread`() {
        val result = executor.run { economy.purchase(buyer.id, buyer, price, null) { "sword" } }
        assertEquals(SculkResult.success("sword"), result)
        assertEquals(BigDecimal("6"), balance())
    }

    @Test
    fun `a refused withdrawal delivers nothing`() {
        var delivered = false
        val result = executor.run { economy.purchase(buyer.id, buyer, BigDecimal("40"), null) { delivered = true } }
        assertInstanceOf(EconomyFailure::class.java, result)
        assertFalse(delivered)
        assertEquals(BigDecimal("10"), balance())
    }

    @Test
    fun `a buyer who is gone before delivery gets the price back`() {
        executor.remove(buyer)
        var delivered = false
        val result = executor.run { economy.purchase(buyer.id, buyer, price, null) { delivered = true } }
        assertTrue((result as PurchaseFailure).refunded, result.message)
        assertFalse(delivered)
        assertEquals(BigDecimal("10"), balance())
    }

    @Test
    fun `a delivery that throws refunds the price and carries the cause`() {
        val result = executor.run { economy.purchase<Unit>(buyer.id, buyer, price, null) { error("inventory full") } }
        val failure = result as PurchaseFailure
        assertTrue(failure.refunded)
        // Coroutines may recreate an exception as it crosses a dispatch, so the cause is compared by type and message.
        assertInstanceOf(IllegalStateException::class.java, failure.cause)
        assertEquals("inventory full", failure.cause?.message)
        assertEquals(BigDecimal("10"), balance())
    }
}
