package studio.sculk.vault.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.vault.Economy
import studio.sculk.vault.EconomyApi
import studio.sculk.vault.EconomyFailure
import java.math.BigDecimal
import java.util.UUID

/**
 * An [Economy] for tests: an in-memory ledger with [currencies], the first the default, that refuses
 * a withdrawal or transfer the balance does not cover. It answers as the real one does for a missing
 * currency over one-currency [api]s, a non-positive amount and an unknown account.
 *
 * Accounts exist only once opened with [createAccount] or [open]; any operation on another fails
 * with [EconomyFailure], since the fake cannot know whether a provider would open one on demand.
 * Formats as the plain amount and the currency name. Thread-safe: every change takes one lock, and
 * every change completes without suspending, so, as on the real one, a cancelled caller never
 * leaves a transaction half done.
 */
@SculkExperimental
public class FakeEconomy(
    currencies: List<String> = listOf("coins"),
    override val api: EconomyApi = EconomyApi.VAULT_UNLOCKED,
    override val providerName: String = "FakeEconomy",
) : Economy {
    private val lock = Any()
    private val currencies = currencies.toList()
    private val balances = HashMap<Pair<UUID, String>, BigDecimal>()
    private val names = HashMap<UUID, String>()

    init {
        require(this.currencies.isNotEmpty()) { "An economy has at least one currency." }
        require(api == EconomyApi.VAULT_UNLOCKED || this.currencies.size == 1) { "Legacy Vault offers one currency." }
    }

    /** Opens [account] with [balances] per currency, zero in any other: a test's starting state. */
    public fun open(account: UUID, name: String = account.toString(), balances: Map<String, BigDecimal> = emptyMap()) {
        synchronized(lock) {
            names[account] = name
            currencies.forEach { this.balances[account to it] = balances[it] ?: BigDecimal.ZERO }
        }
    }

    /** Every account's balance in [currency], for assertions. */
    public fun snapshot(currency: String = currencies.first()): Map<UUID, BigDecimal> =
        synchronized(lock) { balances.filterKeys { it.second == currency }.mapKeys { it.key.first } }

    override suspend fun currencies(): SculkResult<List<String>> = SculkResult.success(currencies)

    override suspend fun balance(account: UUID, currency: String?): SculkResult<BigDecimal> =
        locked(account, currency, "read the balance of $account") { key -> SculkResult.success(balances.getValue(key)) }

    override suspend fun has(account: UUID, amount: BigDecimal, currency: String?): SculkResult<Boolean> {
        invalid(amount)?.let { return it }
        return locked(account, currency, "check the balance of $account") { key -> SculkResult.success(balances.getValue(key) >= amount) }
    }

    override suspend fun deposit(account: UUID, amount: BigDecimal, currency: String?): SculkResult<BigDecimal?> {
        invalid(amount)?.let { return it }
        return locked(account, currency, "deposit $amount to $account") { key ->
            SculkResult.success(balances.getValue(key).add(amount).also { balances[key] = it })
        }
    }

    override suspend fun withdraw(account: UUID, amount: BigDecimal, currency: String?): SculkResult<BigDecimal?> {
        invalid(amount)?.let { return it }
        return locked(account, currency, "withdraw $amount from $account") { key -> take(key, amount, "withdraw $amount from $account") }
    }

    override suspend fun transfer(from: UUID, to: UUID, amount: BigDecimal, currency: String?): SculkResult<Unit> {
        invalid(amount)?.let { return it }
        if (from == to) return SculkFailure.InvalidInput("Transfer", "two different accounts", "$from twice")
        val operation = "transfer $amount from $from to $to"
        return locked(from, currency, operation) { source ->
            val target = to to source.second
            if (target !in balances) return@locked EconomyFailure(operation, "$to has no account", providerName)
            when (val taken = take(source, amount, operation)) {
                is SculkFailure -> taken

                is SculkResult.Success -> {
                    balances[target] = balances.getValue(target).add(amount)
                    SculkResult.ok()
                }
            }
        }
    }

    override suspend fun createAccount(account: UUID, name: String): SculkResult<Boolean> = synchronized(lock) {
        if (account in names) return SculkResult.success(false)
        names[account] = name
        currencies.forEach { balances[account to it] = BigDecimal.ZERO }
        SculkResult.success(true)
    }

    override suspend fun format(amount: BigDecimal, currency: String?): SculkResult<String> {
        val resolved = currency(currency) ?: return unsupported()
        return SculkResult.success("${amount.toPlainString()} $resolved")
    }

    private fun take(key: Pair<UUID, String>, amount: BigDecimal, operation: String): SculkResult<BigDecimal?> {
        val balance = balances.getValue(key)
        if (balance < amount) return EconomyFailure(operation, "insufficient funds", providerName)
        return SculkResult.success(balance.subtract(amount).also { balances[key] = it })
    }

    private fun <T> locked(
        account: UUID,
        currency: String?,
        operation: String,
        action: (Pair<UUID, String>) -> SculkResult<T>,
    ): SculkResult<T> {
        val resolved = currency(currency) ?: return unsupported()
        return synchronized(lock) {
            val key = account to resolved
            if (key !in balances) EconomyFailure(operation, "$account has no account", providerName) else action(key)
        }
    }

    // A one-currency API refuses any named currency, as the real backends do.
    private fun currency(currency: String?): String? = when {
        currency == null -> currencies.first()
        api != EconomyApi.VAULT_UNLOCKED || currencies.size == 1 -> null
        else -> currency.takeIf { it in currencies }
    }

    private fun unsupported() =
        SculkFailure.UnsupportedCapability("Currencies", "$providerName does not offer that currency through ${api.label}")

    private fun invalid(amount: BigDecimal): SculkFailure? =
        if (amount.signum() > 0) null else SculkFailure.InvalidInput("Amount", "a positive amount", amount.toPlainString())
}
