package studio.sculk.vault.testing

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.vault.EconomyApi
import studio.sculk.vault.EconomyFailure
import java.math.BigDecimal
import java.util.UUID

class FakeEconomyTest {
    private val alex = UUID.randomUUID()
    private val sam = UUID.randomUUID()

    @Test
    fun `balances move per currency and transfers are all or nothing`() = runTest {
        val economy = FakeEconomy(listOf("coins", "gems"))
        economy.open(alex, balances = mapOf("coins" to BigDecimal("10"), "gems" to BigDecimal("1")))
        economy.open(sam)

        economy.transfer(alex, sam, BigDecimal("4")).getOrThrow()
        assertInstanceOf(EconomyFailure::class.java, economy.transfer(alex, sam, BigDecimal("2"), "gems"))

        assertEquals(mapOf(alex to BigDecimal("6"), sam to BigDecimal("4")), economy.snapshot())
        assertEquals(BigDecimal("1"), economy.balance(alex, "gems").getOrThrow())
    }

    @Test
    fun `an account that was never opened is refused rather than invented`() = runTest {
        assertInstanceOf(EconomyFailure::class.java, FakeEconomy().deposit(alex, BigDecimal.ONE))
    }

    @Test
    fun `a legacy fake refuses a named currency as the real economy does`() = runTest {
        val economy = FakeEconomy(api = EconomyApi.VAULT)
        economy.open(alex)
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, economy.balance(alex, "coins"))
        assertEquals("1.5 coins", economy.format(BigDecimal("1.5")).getOrThrow())
    }
}
