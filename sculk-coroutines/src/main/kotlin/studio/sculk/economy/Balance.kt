package studio.sculk.economy

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * Something players hold an amount of and spend: a plugin's own currency, tokens, vote points, or
 * money through Vault (`Economy.toBalance()` in `sculk-vault`). [A] is the amount, chosen by the
 * implementation: `Long` or `Int` for points kept as whole numbers, `BigDecimal` for money, so each
 * ledger keeps its own exact arithmetic and no amount is converted on the way.
 *
 * Both calls may be made from any thread and may block; [purchase] makes them from
 * `ExecutionContext.Async`. An amount is positive: an implementation refuses zero or less with
 * `SculkFailure.InvalidInput`, and a withdrawal the balance does not cover with [InsufficientFunds] or
 * a failure of its own. Each call either applies whole or not at all.
 */
@SculkExperimental
public interface Balance<A : Any> {
    /** Takes [amount] from [account]; the balance afterwards, or null when the implementation does not report it. */
    public suspend fun withdraw(account: UUID, amount: A): SculkResult<A?>

    /** Adds [amount] to [account]; the balance afterwards, or null when the implementation does not report it. */
    public suspend fun deposit(account: UUID, amount: A): SculkResult<A?>
}

/** [account] holds [available], or an unknown amount when null, which does not cover [requested]. */
@SculkExperimental
public class InsufficientFunds<out A : Any>(public val account: UUID, public val requested: A, public val available: A?) :
    SculkFailure() {
    override val message: String
        get() = when (available) {
            null -> "$account cannot cover $requested."
            else -> "$account holds $available and cannot cover $requested."
        }
}
