package studio.sculk.vault

import net.milkbowl.vault2.economy.AsyncEconomy
import net.milkbowl.vault2.economy.EconomyResponse
import net.milkbowl.vault2.economy.MultiEconomyResponse
import org.bukkit.Bukkit
import java.math.BigDecimal
import java.util.UUID
import net.milkbowl.vault2.economy.Economy as UnlockedEconomy

/** VaultUnlocked's `net.milkbowl.vault2` economy. Loaded by name only when those classes exist. */
internal class VaultUnlockedBackend(private val plugin: String) : EconomyBackend {
    override val api: EconomyApi get() = EconomyApi.VAULT_UNLOCKED

    private fun provider(): UnlockedEconomy? = Bukkit.getServicesManager().getRegistration(UnlockedEconomy::class.java)?.provider

    private fun economy(): UnlockedEconomy = checkNotNull(provider()) { "The VaultUnlocked economy provider unregistered." }

    // A currency call needs a world; providers without worlds ignore it, and the first world is the default world.
    private val world: String by lazy { Bukkit.getWorlds().firstOrNull()?.name ?: "world" }

    override fun providerName(): String? = provider()?.name

    override fun multiCurrency(): Boolean = provider()?.hasMultiCurrencySupport() == true

    override fun currencies(): Call<List<String>> = Call.Blocking {
        val economy = economy()
        val default = economy.getDefaultCurrency(plugin)
        listOf(default) + economy.currencies().filter { it != default }
    }

    override fun balance(account: UUID, currency: String?): Call<BigDecimal> = choose(
        { if (currency == null) it.balance(plugin, account) else it.balance(plugin, account, world, currency) },
        { if (currency == null) it.balance(plugin, account) else it.balance(plugin, account, world, currency) },
    )

    override fun has(account: UUID, amount: BigDecimal, currency: String?): Call<Boolean> = choose(
        { if (currency == null) it.has(plugin, account, amount) else it.has(plugin, account, world, currency, amount) },
        { if (currency == null) it.has(plugin, account, amount) else it.has(plugin, account, world, currency, amount) },
    )

    override fun deposit(account: UUID, amount: BigDecimal, currency: String?): Call<Outcome> = choose(
        { async ->
            val future = if (currency ==
                null
            ) {
                async.deposit(plugin, account, amount)
            } else {
                async.deposit(plugin, account, world, currency, amount)
            }
            future.thenApply(::outcome)
        },
        { outcome(if (currency == null) it.deposit(plugin, account, amount) else it.deposit(plugin, account, world, currency, amount)) },
    )

    override fun withdraw(account: UUID, amount: BigDecimal, currency: String?): Call<Outcome> = choose(
        { async ->
            val future = if (currency ==
                null
            ) {
                async.withdraw(plugin, account, amount)
            } else {
                async.withdraw(plugin, account, world, currency, amount)
            }
            future.thenApply(::outcome)
        },
        { outcome(if (currency == null) it.withdraw(plugin, account, amount) else it.withdraw(plugin, account, world, currency, amount)) },
    )

    override fun transfer(from: UUID, to: UUID, amount: BigDecimal, currency: String?): Call<Outcome> = choose(
        { async ->
            val future = if (currency ==
                null
            ) {
                async.transfer(plugin, from, to, amount)
            } else {
                async.transfer(plugin, from, to, world, currency, amount)
            }
            future.thenApply { outcome(it, from) }
        },
        {
            outcome(
                if (currency ==
                    null
                ) {
                    it.transfer(plugin, from, to, amount)
                } else {
                    it.transfer(plugin, from, to, world, currency, amount)
                },
                from,
            )
        },
    )

    override fun createAccount(account: UUID, name: String): Call<Boolean> = choose(
        { async ->
            async.hasAccount(account).thenCompose { exists -> if (exists) completed(false) else async.createAccount(account, name, true) }
        },
        { !it.hasAccount(account) && it.createAccount(account, name, true) },
    )

    override fun format(amount: BigDecimal, currency: String?): Call<String> =
        Call.Blocking { if (currency == null) economy().format(plugin, amount) else economy().format(plugin, amount, currency) }

    // Each call reads the provider once, so a provider swapped mid-call is never half used.
    private fun <T> choose(async: (AsyncEconomy) -> java.util.concurrent.CompletableFuture<T>, sync: (UnlockedEconomy) -> T): Call<T> {
        val economy = economy()
        val asynchronous = if (economy.supportsAsync()) economy.async().orElse(null) else null
        return if (asynchronous != null) Call.Ready(async(asynchronous)) else Call.Blocking { sync(economy) }
    }

    private fun completed(value: Boolean) = java.util.concurrent.CompletableFuture.completedFuture(value)

    private fun outcome(response: EconomyResponse) = Outcome(response.transactionSuccess(), response.balance, response.errorMessage)

    private fun outcome(response: MultiEconomyResponse, from: UUID) = Outcome(
        response.type() == EconomyResponse.ResponseType.SUCCESS,
        response.balance(from).orElse(null),
        response.errorMessage(),
    )
}
