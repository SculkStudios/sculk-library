package studio.sculk.vault

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.failureOrNull
import studio.sculk.getOrNull
import studio.sculk.integration.IntegrationLoader
import studio.sculk.paper.PaperIntegrationHost
import studio.sculk.paper.PaperRuntime
import java.math.BigDecimal
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The server's economy, whichever plugin provides it, reached through VaultUnlocked or, when only a
 * legacy provider is registered, through Vault's `Economy` service. Get one with
 * [economy].
 *
 * The provider is looked up at every call, so one that registers after this plugin enabled is used
 * as soon as it does; with none registered, every operation fails with
 * `SculkFailure.UnsupportedCapability`. Accounts are UUIDs and amounts are [BigDecimal]; a legacy
 * provider works in `double`, so amounts beyond its precision are rounded by the provider.
 *
 * Threading: every operation suspends and may be called from any thread. A VaultUnlocked provider
 * that offers asynchronous calls is awaited without occupying a thread; any other call runs in
 * `ExecutionContext.Global` (the main thread on Paper, the global region on Folia and Canvas),
 * where providers written before Folia expect to be called. A provider that blocks there on its
 * database stalls that thread; that is the provider's choice, not this module's.
 *
 * An amount must be positive: zero or less fails with `SculkFailure.InvalidInput`. A refused
 * transaction is an [EconomyFailure] carrying the provider's reason.
 *
 * Money calls complete and report: [deposit], [withdraw] and [transfer] run to the end once started,
 * even when the caller is cancelled (a player quits, an entity context is refused), and return what
 * the provider did, also to a caller whose own context was refused while the provider worked, which
 * then continues on a thread that owns nothing. A provider's asynchronous answer is never cancelled.
 * So take the money first, from `ExecutionContext.Async`, then enter the player's context to deliver
 * what was bought, and refund with [deposit] when that context reports the player `Gone`.
 *
 * Every provider call is bounded by the timeout given to [economy], even a money call that ignores
 * cancellation: a provider that never answers fails with `SculkFailure.Timeout` rather than holding
 * the caller and its scope forever. [EconomyFailure] is the provider's refusal: nothing happened. A money
 * call that fails with `SculkFailure.Timeout`, or with `SculkFailure.OperationFailed` because the provider
 * threw, has an unknown outcome, as the provider may have applied it or still do, so check the balance
 * before trying again. A legacy transfer whose deposit ends that way is not refunded and fails with the
 * same, naming both accounts.
 */
@SculkExperimental
public interface Economy {
    /** The API the next call goes through: VaultUnlocked when its provider is registered, then legacy Vault; null with neither. */
    public val api: EconomyApi?

    /** The name the registered provider reports, or null when none is registered. */
    public val providerName: String?

    /** The provider's currencies, its default first. A legacy provider has one currency, named by its plural name. */
    public suspend fun currencies(): SculkResult<List<String>>

    /** [account]'s balance in [currency], or in the default currency when null. */
    public suspend fun balance(account: UUID, currency: String? = null): SculkResult<BigDecimal>

    /** Whether [account] holds at least [amount]. */
    public suspend fun has(account: UUID, amount: BigDecimal, currency: String? = null): SculkResult<Boolean>

    /** Adds [amount] to [account]; the balance afterwards, or null when the provider does not report it. */
    public suspend fun deposit(account: UUID, amount: BigDecimal, currency: String? = null): SculkResult<BigDecimal?>

    /** Takes [amount] from [account]; the balance afterwards, or null when the provider does not report it. */
    public suspend fun withdraw(account: UUID, amount: BigDecimal, currency: String? = null): SculkResult<BigDecimal?>

    /**
     * Moves [amount] from [from] to [to]. VaultUnlocked transfers in one call; over legacy Vault this
     * withdraws then deposits, and puts the amount back when the deposit is refused.
     */
    public suspend fun transfer(from: UUID, to: UUID, amount: BigDecimal, currency: String? = null): SculkResult<Unit>

    /** Opens an account for [account] under [name]; true when it was created, false when it already existed. */
    public suspend fun createAccount(account: UUID, name: String): SculkResult<Boolean>

    /** [amount] as the provider writes it, such as `$1,234.50`. */
    public suspend fun format(amount: BigDecimal, currency: String? = null): SculkResult<String>

    @SculkExperimental
    public companion object {
        /** How long a provider call may take before it fails with `SculkFailure.Timeout`. */
        public val DEFAULT_PROVIDER_TIMEOUT: Duration = 30.seconds
    }
}

/** Which Vault API an [Economy] reaches its provider through. */
@SculkExperimental
public enum class EconomyApi(public val label: String) {
    /** `net.milkbowl.vault2`: UUID accounts, `BigDecimal`, currencies, optional asynchronous calls. */
    VAULT_UNLOCKED("VaultUnlocked"),

    /** `net.milkbowl.vault`: the original `Economy` service, one currency, `double` amounts. */
    VAULT("Vault"),
}

/** The economy provider refused a transaction; [reason] is the provider's own message. */
@SculkExperimental
public class EconomyFailure(public val operation: String, public val reason: String, public val provider: String) : SculkFailure() {
    override val message: String get() = "$provider refused to $operation: $reason."
}

/**
 * The economy for [runtime]'s plugin. With [api] null it prefers a VaultUnlocked provider and falls
 * back to a legacy Vault one at each call; given an API, it uses only that one.
 *
 * Fails with `SculkFailure.MissingIntegration` when the Vault plugin (VaultUnlocked or the original)
 * is not installed, or when [api] asks for VaultUnlocked and only the original Vault is. Every
 * provider call is bounded by [providerTimeout]; see [Economy] for what a timeout means. A plugin
 * using this lists Vault under `softdepend` and shades this module, as the guide explains.
 */
@SculkExperimental
public fun economy(
    runtime: PaperRuntime,
    api: EconomyApi? = null,
    providerTimeout: Duration = Economy.DEFAULT_PROVIDER_TIMEOUT,
): SculkResult<Economy> {
    require(providerTimeout.isPositive() && providerTimeout.isFinite()) { "providerTimeout is positive and finite, not $providerTimeout." }
    val wantsUnlocked = api == null || api == EconomyApi.VAULT_UNLOCKED
    val wantsLegacy = api == null || api == EconomyApi.VAULT
    val unlockedResult = if (wantsUnlocked) Backends.unlocked(runtime.plugin.name, PaperIntegrationHost) else null
    val legacyResult = if (wantsLegacy) Backends.legacy(PaperIntegrationHost) else null
    val failures = listOfNotNull(unlockedResult?.failureOrNull(), legacyResult?.failureOrNull())
    // A changed upstream is reported as such rather than hidden behind the other API.
    failures.firstOrNull { it !is SculkFailure.MissingIntegration }?.let { return it }
    val unlocked = unlockedResult?.getOrNull()
    val legacy = legacyResult?.getOrNull()
    if (unlocked == null && legacy == null) {
        val notReady = failures.firstOrNull { it.hint == IntegrationLoader.NOT_READY_HINT }
        return notReady?.let { SculkFailure.MissingIntegration(api?.label ?: "Vault", it.hint) }
            ?: SculkFailure.MissingIntegration(api?.label ?: "Vault")
    }
    val blocking = runtime.scope.execution.dispatcher(ExecutionContext.Global)
    return SculkResult.success(VaultEconomy(blocking, listOfNotNull(unlocked, legacy), providerTimeout))
}
