// Test economies implement the deprecated Vault 1 and VaultUnlocked members both adapters call.
@file:Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")

package studio.sculk.itest.integrations

import net.milkbowl.vault2.economy.AccountPermission
import net.milkbowl.vault2.economy.EconomyResponse
import org.bukkit.Bukkit
import org.bukkit.OfflinePlayer
import java.math.BigDecimal
import java.util.Optional
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import net.milkbowl.vault.economy.Economy as LegacyEconomy
import net.milkbowl.vault.economy.EconomyResponse as LegacyResponse
import net.milkbowl.vault2.economy.Economy as UnlockedEconomy

/** Balances per account and currency, shared by both test providers. Records the thread of every call. */
class TestLedger {
    val balances = ConcurrentHashMap<Pair<UUID, String>, BigDecimal>()
    val names = ConcurrentHashMap<UUID, String>()

    @Volatile var lastCallOnGlobalThread: Boolean? = null

    fun touch() {
        lastCallOnGlobalThread = Bukkit.isGlobalTickThread()
    }

    fun balance(account: UUID, currency: String): BigDecimal = balances[account to currency] ?: BigDecimal.ZERO

    @Synchronized
    fun add(account: UUID, currency: String, amount: BigDecimal): BigDecimal = balance(account, currency).add(amount).also { balances[account to currency] = it }

    @Synchronized
    fun take(account: UUID, currency: String, amount: BigDecimal): BigDecimal? {
        val balance = balance(account, currency)
        if (balance < amount) return null
        return balance.subtract(amount).also { balances[account to currency] = it }
    }
}

/** A two-currency VaultUnlocked provider with synchronous calls only, as most providers are. */
class TestUnlockedEconomy(private val ledger: TestLedger) : UnlockedEconomy {
    private fun currency(currency: String?) = currency ?: "coins"

    override fun isEnabled() = true

    override fun getName() = "SculkTestUnlocked"

    override fun hasSharedAccountSupport() = false

    override fun hasMultiCurrencySupport() = true

    override fun fractionalDigits(pluginName: String) = 2

    override fun format(amount: BigDecimal) = "${amount.toPlainString()} coins"

    override fun format(pluginName: String, amount: BigDecimal) = format(amount)

    override fun format(amount: BigDecimal, currency: String) = "${amount.toPlainString()} $currency"

    override fun format(pluginName: String, amount: BigDecimal, currency: String) = format(amount, currency)

    override fun hasCurrency(currency: String) = currency == "coins" || currency == "gems"

    override fun getDefaultCurrency(pluginName: String) = "coins"

    override fun defaultCurrencyNamePlural(pluginName: String) = "coins"

    override fun defaultCurrencyNameSingular(pluginName: String) = "coin"

    override fun currencies(): Collection<String> = listOf("coins", "gems")

    override fun createAccount(accountID: UUID, name: String) = createAccount(accountID, name, true)

    override fun createAccount(accountID: UUID, name: String, player: Boolean): Boolean {
        ledger.touch()
        return ledger.names.putIfAbsent(accountID, name) == null
    }

    override fun createAccount(accountID: UUID, name: String, worldName: String) = createAccount(accountID, name, true)

    override fun createAccount(accountID: UUID, name: String, worldName: String, player: Boolean) = createAccount(accountID, name, player)

    override fun getUUIDNameMap(): Map<UUID, String> = ledger.names.toMap()

    override fun getAccountName(accountID: UUID): Optional<String> = Optional.ofNullable(ledger.names[accountID])

    override fun hasAccount(accountID: UUID) = ledger.names.containsKey(accountID)

    override fun hasAccount(accountID: UUID, worldName: String) = hasAccount(accountID)

    override fun renameAccount(accountID: UUID, name: String) = ledger.names.replace(accountID, name) != null

    override fun renameAccount(plugin: String, accountID: UUID, name: String) = renameAccount(accountID, name)

    override fun deleteAccount(plugin: String, accountID: UUID) = ledger.names.remove(accountID) != null

    override fun accountSupportsCurrency(plugin: String, accountID: UUID, currency: String) = hasCurrency(currency)

    override fun accountSupportsCurrency(plugin: String, accountID: UUID, currency: String, world: String) = hasCurrency(currency)

    override fun getBalance(pluginName: String, accountID: UUID): BigDecimal = getBalance(pluginName, accountID, "world", "coins")

    override fun getBalance(pluginName: String, accountID: UUID, world: String): BigDecimal = getBalance(pluginName, accountID, world, "coins")

    override fun getBalance(pluginName: String, accountID: UUID, world: String, currency: String): BigDecimal {
        ledger.touch()
        return ledger.balance(accountID, currency)
    }

    override fun has(pluginName: String, accountID: UUID, amount: BigDecimal) = has(pluginName, accountID, "world", "coins", amount)

    override fun has(pluginName: String, accountID: UUID, worldName: String, amount: BigDecimal) = has(pluginName, accountID, worldName, "coins", amount)

    override fun has(pluginName: String, accountID: UUID, worldName: String, currency: String, amount: BigDecimal): Boolean {
        ledger.touch()
        return ledger.balance(accountID, currency) >= amount
    }

    override fun withdraw(pluginName: String, accountID: UUID, amount: BigDecimal) = withdraw(pluginName, accountID, "world", "coins", amount)

    override fun withdraw(pluginName: String, accountID: UUID, worldName: String, amount: BigDecimal) = withdraw(pluginName, accountID, worldName, "coins", amount)

    override fun withdraw(pluginName: String, accountID: UUID, worldName: String, currency: String, amount: BigDecimal): EconomyResponse {
        ledger.touch()
        val balance = ledger.take(accountID, currency(currency), amount)
            ?: return EconomyResponse(amount, ledger.balance(accountID, currency), EconomyResponse.ResponseType.FAILURE, "not enough $currency")
        return EconomyResponse(amount, balance, EconomyResponse.ResponseType.SUCCESS, "")
    }

    override fun deposit(pluginName: String, accountID: UUID, amount: BigDecimal) = deposit(pluginName, accountID, "world", "coins", amount)

    override fun deposit(pluginName: String, accountID: UUID, worldName: String, amount: BigDecimal) = deposit(pluginName, accountID, worldName, "coins", amount)

    override fun deposit(pluginName: String, accountID: UUID, worldName: String, currency: String, amount: BigDecimal): EconomyResponse {
        ledger.touch()
        return EconomyResponse(amount, ledger.add(accountID, currency(currency), amount), EconomyResponse.ResponseType.SUCCESS, "")
    }

    override fun createSharedAccount(pluginName: String, accountID: UUID, name: String, owner: UUID) = false

    override fun isAccountOwner(pluginName: String, accountID: UUID, uuid: UUID) = accountID == uuid

    override fun setOwner(pluginName: String, accountID: UUID, uuid: UUID) = false

    override fun isAccountMember(pluginName: String, accountID: UUID, uuid: UUID) = accountID == uuid

    override fun addAccountMember(pluginName: String, accountID: UUID, uuid: UUID) = false

    override fun addAccountMember(pluginName: String, accountID: UUID, uuid: UUID, vararg initialPermissions: AccountPermission) = false

    override fun removeAccountMember(pluginName: String, accountID: UUID, uuid: UUID) = false

    override fun hasAccountPermission(pluginName: String, accountID: UUID, uuid: UUID, permission: AccountPermission) = accountID == uuid

    override fun updateAccountPermission(pluginName: String, accountID: UUID, uuid: UUID, permission: AccountPermission, value: Boolean) = false
}

/** A legacy Vault provider over the same ledger, in its one currency, coins. */
class TestLegacyEconomy(private val ledger: TestLedger) : LegacyEconomy {
    private fun byName(): Nothing = throw UnsupportedOperationException("Accounts are addressed by player, not name.")

    private fun response(amount: Double, balance: BigDecimal?, error: String?) = LegacyResponse(
        amount,
        balance?.toDouble() ?: 0.0,
        if (error == null) LegacyResponse.ResponseType.SUCCESS else LegacyResponse.ResponseType.FAILURE,
        error.orEmpty(),
    )

    private fun noBanks() = LegacyResponse(0.0, 0.0, LegacyResponse.ResponseType.NOT_IMPLEMENTED, "no banks")

    override fun isEnabled() = true

    override fun getName() = "SculkTestLegacy"

    override fun hasBankSupport() = false

    override fun fractionalDigits() = 2

    override fun format(amount: Double) = "%.2f coins".format(amount)

    override fun currencyNamePlural() = "coins"

    override fun currencyNameSingular() = "coin"

    override fun hasAccount(playerName: String): Boolean = byName()

    override fun hasAccount(player: OfflinePlayer) = ledger.names.containsKey(player.uniqueId)

    override fun hasAccount(playerName: String, worldName: String): Boolean = byName()

    override fun hasAccount(player: OfflinePlayer, worldName: String) = hasAccount(player)

    override fun getBalance(playerName: String): Double = byName()

    override fun getBalance(player: OfflinePlayer): Double {
        ledger.touch()
        return ledger.balance(player.uniqueId, "coins").toDouble()
    }

    override fun getBalance(playerName: String, world: String): Double = byName()

    override fun getBalance(player: OfflinePlayer, world: String) = getBalance(player)

    override fun has(playerName: String, amount: Double): Boolean = byName()

    override fun has(player: OfflinePlayer, amount: Double) = getBalance(player) >= amount

    override fun has(playerName: String, worldName: String, amount: Double): Boolean = byName()

    override fun has(player: OfflinePlayer, worldName: String, amount: Double) = has(player, amount)

    override fun withdrawPlayer(playerName: String, amount: Double): LegacyResponse = byName()

    override fun withdrawPlayer(player: OfflinePlayer, amount: Double): LegacyResponse {
        ledger.touch()
        val balance = ledger.take(player.uniqueId, "coins", BigDecimal.valueOf(amount))
        return response(amount, balance ?: ledger.balance(player.uniqueId, "coins"), if (balance == null) "not enough coins" else null)
    }

    override fun withdrawPlayer(playerName: String, worldName: String, amount: Double): LegacyResponse = byName()

    override fun withdrawPlayer(player: OfflinePlayer, worldName: String, amount: Double) = withdrawPlayer(player, amount)

    override fun depositPlayer(playerName: String, amount: Double): LegacyResponse = byName()

    override fun depositPlayer(player: OfflinePlayer, amount: Double): LegacyResponse {
        ledger.touch()
        return response(amount, ledger.add(player.uniqueId, "coins", BigDecimal.valueOf(amount)), null)
    }

    override fun depositPlayer(playerName: String, worldName: String, amount: Double): LegacyResponse = byName()

    override fun depositPlayer(player: OfflinePlayer, worldName: String, amount: Double) = depositPlayer(player, amount)

    override fun createBank(name: String, player: String) = noBanks()

    override fun createBank(name: String, player: OfflinePlayer) = noBanks()

    override fun deleteBank(name: String) = noBanks()

    override fun bankBalance(name: String) = noBanks()

    override fun bankHas(name: String, amount: Double) = noBanks()

    override fun bankWithdraw(name: String, amount: Double) = noBanks()

    override fun bankDeposit(name: String, amount: Double) = noBanks()

    override fun isBankOwner(name: String, playerName: String) = noBanks()

    override fun isBankOwner(name: String, player: OfflinePlayer) = noBanks()

    override fun isBankMember(name: String, playerName: String) = noBanks()

    override fun isBankMember(name: String, player: OfflinePlayer) = noBanks()

    override fun getBanks(): List<String> = emptyList()

    override fun createPlayerAccount(playerName: String): Boolean = byName()

    override fun createPlayerAccount(player: OfflinePlayer): Boolean {
        ledger.touch()
        return ledger.names.putIfAbsent(player.uniqueId, player.uniqueId.toString()) == null
    }

    override fun createPlayerAccount(playerName: String, worldName: String): Boolean = byName()

    override fun createPlayerAccount(player: OfflinePlayer, worldName: String) = createPlayerAccount(player)
}
