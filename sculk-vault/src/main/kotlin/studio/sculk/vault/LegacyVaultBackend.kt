// Vault's original API is deprecated in favour of VaultUnlocked's; this backend exists to serve providers that only implement it.
@file:Suppress("DEPRECATION")

package studio.sculk.vault

import net.milkbowl.vault.economy.Economy
import net.milkbowl.vault.economy.EconomyResponse
import org.bukkit.Bukkit
import org.bukkit.OfflinePlayer
import java.math.BigDecimal
import java.util.UUID

/** Vault's original `Economy` service: one currency, `double` amounts, blocking calls. Loaded by name only when it exists. */
internal class LegacyVaultBackend : EconomyBackend {
    override val api: EconomyApi get() = EconomyApi.VAULT

    private fun provider(): Economy? = Bukkit.getServicesManager().getRegistration(Economy::class.java)?.provider

    private fun economy(): Economy = checkNotNull(provider()) { "The Vault economy provider unregistered." }

    // Resolving by UUID needs no lookup; the player need not be online.
    private fun player(account: UUID): OfflinePlayer = Bukkit.getOfflinePlayer(account)

    override fun providerName(): String? = provider()?.name

    override fun multiCurrency(): Boolean = false

    override fun currencies(): Call<List<String>> = Call.Blocking { listOf(economy().currencyNamePlural()) }

    override fun balance(account: UUID, currency: String?): Call<BigDecimal> =
        Call.Blocking { BigDecimal.valueOf(economy().getBalance(player(account))) }

    override fun has(account: UUID, amount: BigDecimal, currency: String?): Call<Boolean> =
        Call.Blocking { economy().has(player(account), amount.toDouble()) }

    override fun deposit(account: UUID, amount: BigDecimal, currency: String?): Call<Outcome> =
        Call.Blocking { outcome(economy().depositPlayer(player(account), amount.toDouble())) }

    override fun withdraw(account: UUID, amount: BigDecimal, currency: String?): Call<Outcome> =
        Call.Blocking { outcome(economy().withdrawPlayer(player(account), amount.toDouble())) }

    override fun transfer(from: UUID, to: UUID, amount: BigDecimal, currency: String?): Call<Outcome>? = null

    override fun createAccount(account: UUID, name: String): Call<Boolean> = Call.Blocking {
        val economy = economy()
        !economy.hasAccount(player(account)) && economy.createPlayerAccount(player(account))
    }

    override fun format(amount: BigDecimal, currency: String?): Call<String> = Call.Blocking { economy().format(amount.toDouble()) }

    private fun outcome(response: EconomyResponse) =
        Outcome(response.transactionSuccess(), BigDecimal.valueOf(response.balance), response.errorMessage)
}
