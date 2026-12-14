package studio.sculk.testkit

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.economy.Balance
import studio.sculk.economy.InsufficientFunds
import studio.sculk.testing.Faults
import java.math.BigDecimal
import java.util.UUID

/**
 * A [Balance] for tests: an in-memory ledger in which every account starts at [zero], that refuses a
 * non-positive amount with `SculkFailure.InvalidInput` and a withdrawal the balance does not cover with
 * [InsufficientFunds]. [plus] and [minus] are the amount's arithmetic; [longs], [ints] and [decimals]
 * supply it for the usual types.
 *
 * [faults] fails the next `withdraw` or `deposit` with a given failure, having changed nothing; a
 * timeout or a lost call cannot be modelled by a ledger that answers at once, so those kinds are
 * refused. Thread-safe: every change takes one lock and completes without suspending.
 */
@SculkExperimental
public class FakeBalance<A : Comparable<A>>(private val zero: A, private val plus: (A, A) -> A, private val minus: (A, A) -> A) :
    Balance<A> {
    private val lock = Any()
    private val balances = HashMap<UUID, A>()

    /** Faults for the next calls, named `withdraw` and `deposit`; only [Faults.Kind.FAIL] applies. */
    public val faults: Faults = Faults(
        "FakeBalance",
        mapOf(
            Faults.Kind.TIME_OUT to "the ledger answers at once, so no caller waits long enough to time out",
            Faults.Kind.DROP to "a withdrawal or deposit returns what it did, so none is lost on the way",
        ),
    )

    /** Sets [account]'s balance to [amount]: a test's starting state. */
    public fun set(account: UUID, amount: A) {
        synchronized(lock) { balances[account] = amount }
    }

    /** [account]'s balance, [zero] when nothing was ever set or moved. */
    public operator fun get(account: UUID): A = synchronized(lock) { balances[account] ?: zero }

    /** Every account that was set or moved, with its balance, for assertions. */
    public fun snapshot(): Map<UUID, A> = synchronized(lock) { balances.toMap() }

    override suspend fun withdraw(account: UUID, amount: A): SculkResult<A?> {
        invalid(amount)?.let { return it }
        faults.take("withdraw", FAIL)?.failure?.let { return it }
        return synchronized(lock) {
            val held = balances[account] ?: zero
            if (held < amount) return InsufficientFunds(account, amount, held)
            SculkResult.success(minus(held, amount).also { balances[account] = it })
        }
    }

    override suspend fun deposit(account: UUID, amount: A): SculkResult<A?> {
        invalid(amount)?.let { return it }
        faults.take("deposit", FAIL)?.failure?.let { return it }
        return synchronized(lock) { SculkResult.success(plus(balances[account] ?: zero, amount).also { balances[account] = it }) }
    }

    private fun invalid(amount: A): SculkFailure? =
        if (amount > zero) null else SculkFailure.InvalidInput("Amount", "a positive amount", amount.toString())

    @SculkExperimental
    public companion object {
        private val FAIL = setOf(Faults.Kind.FAIL)

        /** A ledger of whole `Long` amounts, such as points or tokens. */
        public fun longs(): FakeBalance<Long> = FakeBalance(0L, Long::plus, Long::minus)

        /** A ledger of whole `Int` amounts. */
        public fun ints(): FakeBalance<Int> = FakeBalance(0, Int::plus, Int::minus)

        /** A ledger of exact decimal amounts, such as money. */
        public fun decimals(): FakeBalance<BigDecimal> = FakeBalance(BigDecimal.ZERO, BigDecimal::add, BigDecimal::subtract)
    }
}
