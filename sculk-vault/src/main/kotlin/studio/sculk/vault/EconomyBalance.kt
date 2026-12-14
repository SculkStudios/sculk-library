package studio.sculk.vault

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.economy.Balance
import java.math.BigDecimal
import java.util.UUID

/**
 * This economy as a [Balance] of [currency], the default when null, for code written over any balance:
 * a shop that sells for money or for a plugin's own points, and `purchase`, which refunds a delivery
 * that did not happen. Withdrawals and deposits behave exactly as [Economy.withdraw] and
 * [Economy.deposit], including the unknown outcome of a timed-out call.
 */
@SculkExperimental
public fun Economy.toBalance(currency: String? = null): Balance<BigDecimal> = EconomyBalance(this, currency)

private class EconomyBalance(private val economy: Economy, private val currency: String?) : Balance<BigDecimal> {
    override suspend fun withdraw(account: UUID, amount: BigDecimal): SculkResult<BigDecimal?> = economy.withdraw(account, amount, currency)

    override suspend fun deposit(account: UUID, amount: BigDecimal): SculkResult<BigDecimal?> = economy.deposit(account, amount, currency)

    override fun toString(): String = "Balance(${economy.providerName ?: "no provider"}, ${currency ?: "default currency"})"
}
