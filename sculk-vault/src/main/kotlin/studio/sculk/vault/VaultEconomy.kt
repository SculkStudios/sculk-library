package studio.sculk.vault

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.integration.IntegrationHost
import studio.sculk.integration.IntegrationLoader
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/** One provider call: a future the provider completes itself, or blocking work to run where providers expect it. */
internal sealed interface Call<T> {
    class Ready<T>(val future: CompletableFuture<T>) : Call<T>

    class Blocking<T>(val work: () -> T) : Call<T>
}

/** What a provider reported for a deposit, withdrawal or transfer. */
internal class Outcome(val success: Boolean, val balance: BigDecimal?, val error: String?)

/** A Vault API over the registered provider, with no upstream type in its signatures. */
internal interface EconomyBackend {
    val api: EconomyApi

    /** The registered provider's name, or null with none registered. Cheap: a services-manager lookup. */
    fun providerName(): String?

    fun multiCurrency(): Boolean

    fun currencies(): Call<List<String>>

    fun balance(account: UUID, currency: String?): Call<BigDecimal>

    fun has(account: UUID, amount: BigDecimal, currency: String?): Call<Boolean>

    fun deposit(account: UUID, amount: BigDecimal, currency: String?): Call<Outcome>

    fun withdraw(account: UUID, amount: BigDecimal, currency: String?): Call<Outcome>

    /** One-call transfer, or null when the API has none. */
    fun transfer(from: UUID, to: UUID, amount: BigDecimal, currency: String?): Call<Outcome>?

    fun createAccount(account: UUID, name: String): Call<Boolean>

    fun format(amount: BigDecimal, currency: String?): Call<String>
}

/** Probes for each API and loads its backend by name, so neither links where its classes are absent. */
internal object Backends {
    private val PLUGINS = listOf("VaultUnlocked", "Vault")

    fun unlocked(plugin: String, host: IntegrationHost? = null): SculkResult<EconomyBackend> = IntegrationLoader.load(
        integration = EconomyApi.VAULT_UNLOCKED.label,
        probe = "net.milkbowl.vault2.economy.Economy",
        anchor = Backends::class.java,
        adapter = "VaultUnlockedBackend",
        type = EconomyBackend::class.java,
        plugins = PLUGINS,
        host = host,
        arguments = listOf(String::class.java to plugin),
    )

    fun legacy(host: IntegrationHost? = null): SculkResult<EconomyBackend> = IntegrationLoader.load(
        integration = EconomyApi.VAULT.label,
        probe = "net.milkbowl.vault.economy.Economy",
        anchor = Backends::class.java,
        adapter = "LegacyVaultBackend",
        type = EconomyBackend::class.java,
        plugins = PLUGINS,
        host = host,
    )
}

internal class VaultEconomy(
    private val blocking: CoroutineContext,
    private val backends: List<EconomyBackend>,
    private val providerTimeout: Duration = Economy.DEFAULT_PROVIDER_TIMEOUT,
) : Economy {
    private fun current(): EconomyBackend? = backends.firstOrNull { it.providerName() != null }

    override val api: EconomyApi? get() = current()?.api

    override val providerName: String? get() = current()?.providerName()

    override suspend fun currencies(): SculkResult<List<String>> = perform("list currencies", null) { it.currencies() }

    override suspend fun balance(account: UUID, currency: String?): SculkResult<BigDecimal> =
        perform("read the balance of $account", currency) { it.balance(account, currency) }

    override suspend fun has(account: UUID, amount: BigDecimal, currency: String?): SculkResult<Boolean> {
        positive(amount)?.let { return it }
        return perform("check the balance of $account", currency) { it.has(account, amount, currency) }
    }

    // Money calls run to the end and report what happened, even for a cancelled caller: a cancellation
    // thrown in their place would hide a balance that changed, or strand a transfer between its halves.
    override suspend fun deposit(account: UUID, amount: BigDecimal, currency: String?): SculkResult<BigDecimal?> =
        withContext(NonCancellable) {
            transaction("deposit $amount to $account", amount, currency) { it.deposit(account, amount, currency) }
        }

    override suspend fun withdraw(account: UUID, amount: BigDecimal, currency: String?): SculkResult<BigDecimal?> =
        withContext(NonCancellable) {
            transaction("withdraw $amount from $account", amount, currency) { it.withdraw(account, amount, currency) }
        }

    override suspend fun transfer(from: UUID, to: UUID, amount: BigDecimal, currency: String?): SculkResult<Unit> =
        withContext(NonCancellable) { move(from, to, amount, currency) }

    private suspend fun move(from: UUID, to: UUID, amount: BigDecimal, currency: String?): SculkResult<Unit> {
        val operation = "transfer $amount from $from to $to"
        positive(amount)?.let { return it }
        if (from == to) return SculkFailure.InvalidInput("Transfer", "two different accounts", "$from twice")
        val backend = backend(currency) { return it }
        val direct = try {
            backend.transfer(from, to, amount, currency)
        } catch (failure: Exception) {
            return SculkFailure.OperationFailed(operation, failure)
        }
        if (direct != null) {
            return outcome(operation, backend) { direct }.let { result -> if (result is SculkFailure) result else SculkResult.ok() }
        }
        val taken = outcome("withdraw $amount from $from", backend) { backend.withdraw(from, amount, currency) }
        if (taken is SculkFailure) return taken
        val given = outcome("deposit $amount to $to", backend) { backend.deposit(to, amount, currency) }
        if (given is EconomyFailure) {
            // Puts the money back; if that fails too, the failure names both so an operator can repair it.
            val refund = outcome("refund $amount to $from", backend) { backend.deposit(from, amount, currency) }
            if (refund is SculkFailure) {
                return EconomyFailure(
                    operation,
                    "${given.describe()} Refunding $from also failed: ${refund.describe()}",
                    name(backend),
                )
            }
            return given
        }
        return if (given is SculkFailure) unsettled(operation, given, from, to, amount) else SculkResult.ok()
    }

    // Only a refusal says the deposit did not happen; one that timed out or threw may have paid, and a refund would then create money.
    private fun unsettled(operation: String, deposit: SculkFailure, from: UUID, to: UUID, amount: BigDecimal): SculkFailure {
        val hint = "$amount was taken from $from, and whether $to received it is unknown, so nothing was refunded. " +
            "Check both balances before putting it right."
        return when (deposit) {
            is SculkFailure.Timeout -> SculkFailure.Timeout("The economy provider's answer to: $operation", deposit.limit, hint)
            else -> SculkFailure.OperationFailed(operation, deposit.cause ?: IllegalStateException(deposit.describe()), hint)
        }
    }

    override suspend fun createAccount(account: UUID, name: String): SculkResult<Boolean> =
        perform("create an account for $account", null) { it.createAccount(account, name) }

    override suspend fun format(amount: BigDecimal, currency: String?): SculkResult<String> =
        perform("format $amount", currency) { it.format(amount, currency) }

    private suspend fun transaction(
        operation: String,
        amount: BigDecimal,
        currency: String?,
        call: (EconomyBackend) -> Call<Outcome>,
    ): SculkResult<BigDecimal?> {
        positive(amount)?.let { return it }
        val backend = backend(currency) { return it }
        return outcome(operation, backend) { call(backend) }
    }

    private suspend fun outcome(operation: String, backend: EconomyBackend, call: () -> Call<Outcome>): SculkResult<BigDecimal?> =
        when (val result = execute(operation, call)) {
            is SculkResult.Success -> {
                val outcome = result.value
                if (outcome.success) {
                    SculkResult.success(
                        outcome.balance,
                    )
                } else {
                    EconomyFailure(operation, outcome.error ?: "no reason given", name(backend))
                }
            }

            is SculkFailure -> result
        }

    private suspend fun <T> perform(operation: String, currency: String?, call: (EconomyBackend) -> Call<T>): SculkResult<T> {
        val backend = backend(currency) { return it }
        return execute(operation) { call(backend) }
    }

    private inline fun backend(currency: String?, fail: (SculkFailure) -> Nothing): EconomyBackend {
        val backend = current() ?: fail(
            SculkFailure.UnsupportedCapability(
                "Economy",
                "no economy plugin has registered with ${backends.joinToString(" or ") {
                    it.api.label
                }}",
            ),
        )
        if (currency != null && !backend.multiCurrency()) {
            fail(SculkFailure.UnsupportedCapability("Currencies", "${name(backend)} offers one currency through ${backend.api.label}"))
        }
        return backend
    }

    // Bounded even inside NonCancellable: a provider whose future never completes, or a stalled main
    // thread, must not hold the caller, or the scope closing it, forever.
    private suspend fun <T> execute(operation: String, call: () -> Call<T>): SculkResult<T> {
        val prepared = try {
            call()
        } catch (failure: Exception) {
            return SculkFailure.OperationFailed(operation, failure)
        }
        // Kept where the provider answers: a caller whose own context then refuses to resume it, as when it runs on a
        // player who left, still learns what the provider did, and a transfer goes on to its second half.
        val answered = AtomicReference<SculkResult<T>>()
        return try {
            withTimeoutOrNull(providerTimeout) {
                when (prepared) {
                    is Call.Ready -> SculkResult.success(prepared.future.await())
                    is Call.Blocking -> withContext(blocking) { answer(operation) { prepared.work() }.also(answered::set) }
                }
            } ?: SculkFailure.Timeout(
                "The economy provider's answer to: $operation",
                providerTimeout,
                "The outcome is unknown: the provider may still apply it. Check the balance before trying again.",
            )
        } catch (cancelled: CancellationException) {
            answered.get() ?: (prepared as? Call.Ready)?.future?.takeIf { it.isDone }?.let { done -> answer(operation, done::join) }
                ?: throw cancelled
        } catch (failure: Exception) {
            SculkFailure.OperationFailed(operation, failure)
        }
    }

    private inline fun <T> answer(operation: String, work: () -> T): SculkResult<T> = try {
        SculkResult.success(work())
    } catch (failure: Exception) {
        SculkFailure.OperationFailed(operation, (failure as? CompletionException)?.cause ?: failure)
    }

    private fun name(backend: EconomyBackend): String = backend.providerName() ?: backend.api.label

    private fun positive(amount: BigDecimal): SculkFailure? =
        if (amount.signum() > 0) null else SculkFailure.InvalidInput("Amount", "a positive amount", amount.toPlainString())
}
