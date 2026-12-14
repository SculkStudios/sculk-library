package studio.sculk.vault

import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.economy.Balance
import studio.sculk.economy.UndeliveredPurchase
import studio.sculk.economy.purchase
import studio.sculk.execution.EntityRef
import studio.sculk.failureOrNull
import studio.sculk.paper.ref
import java.math.BigDecimal
import java.util.UUID

/**
 * Charges [player] [price] in [currency], the default when null, and hands over what they bought with
 * [deliver]: the order that never leaves a player paying for nothing. Call it from a coroutine in a
 * Sculk scope, on any thread.
 *
 * The price is withdrawn first, from `ExecutionContext.Async`; a refused withdrawal returns the
 * provider's failure and [deliver] never runs. [deliver] then runs on [player]'s own thread, where the
 * player and their inventory may be touched, and its value is returned. When the player is gone before
 * it can run, or it throws, the price is deposited back and the result is a [PurchaseFailure] saying
 * whether that refund went through. When the calling coroutine is cancelled before [deliver] starts,
 * the price is deposited back before the cancellation goes on; once it has started, it runs to the end
 * and nothing is refunded. A timed-out withdrawal or refund has the unknown outcome [Economy] describes.
 */
@SculkExperimental
public suspend fun <T> Economy.purchase(player: Player, price: BigDecimal, currency: String? = null, deliver: () -> T): SculkResult<T> =
    purchase(player.uniqueId, player.ref, price, currency, deliver)

/**
 * [purchase] for [account], delivering in [holder]'s context: for a caller that holds a UUID and an
 * entity reference rather than a [Player]. It is the purchase every [Balance] offers, over [toBalance].
 */
@SculkExperimental
public suspend fun <T> Economy.purchase(
    account: UUID,
    holder: EntityRef,
    price: BigDecimal,
    currency: String? = null,
    deliver: () -> T,
): SculkResult<T> = when (val bought = toBalance(currency).purchase(account, holder, price, deliver)) {
    is UndeliveredPurchase<*> -> PurchaseFailure(bought.reason, moneyOf(bought.refund), bought.cause)
    else -> bought
}

// The refund came from this economy's balance, so a balance it reports is always a BigDecimal.
private fun moneyOf(refund: SculkResult<*>): SculkResult<BigDecimal?> = when (refund) {
    is SculkResult.Success -> SculkResult.success(refund.value as? BigDecimal)
    is SculkFailure -> refund
}

/**
 * This economy as a [Balance] of [currency], the default when null, for code written over any balance:
 * a shop that sells for money or for a plugin's own points. Withdrawals and
 * deposits behave exactly as [Economy.withdraw] and [Economy.deposit].
 */
@SculkExperimental
public fun Economy.toBalance(currency: String? = null): Balance<BigDecimal> = EconomyBalance(this, currency)

private class EconomyBalance(private val economy: Economy, private val currency: String?) : Balance<BigDecimal> {
    override suspend fun withdraw(account: UUID, amount: BigDecimal): SculkResult<BigDecimal?> = economy.withdraw(account, amount, currency)

    override suspend fun deposit(account: UUID, amount: BigDecimal): SculkResult<BigDecimal?> = economy.deposit(account, amount, currency)

    override fun toString(): String = "Balance(${economy.providerName ?: "no provider"}, ${currency ?: "default currency"})"
}

/**
 * A purchase took the price and delivered nothing, because of [reason]. [refund] is the deposit that
 * gave the price back: a success, or the failure that left the player charged, whose balance then
 * needs checking by hand.
 */
@SculkExperimental
public class PurchaseFailure(
    public val reason: String,
    public val refund: SculkResult<BigDecimal?>,
    override val cause: Throwable? = null,
) : SculkFailure() {
    /** Whether the price went back to the player. */
    public val refunded: Boolean get() = refund is SculkResult.Success

    override val message: String
        get() = when (val failed = refund.failureOrNull()) {
            null -> "The purchase was not delivered ($reason); the price was refunded."
            else -> "The purchase was not delivered ($reason) and the refund failed: ${failed.message}"
        }
}
