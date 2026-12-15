package docs.pages.guides_integrations

import docs.given.unreachable
import kotlinx.coroutines.launch
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.ServicePriority
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.economy.Balance
import studio.sculk.economy.InsufficientFunds
import studio.sculk.economy.UndeliveredPurchase
import studio.sculk.economy.purchase
import studio.sculk.config.ConfigFile
import studio.sculk.craftengine.craftEngineItems
import studio.sculk.floodgate.bedrockPlayers
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.item.CustomItems
import studio.sculk.item.ItemRef
import studio.sculk.luckperms.luckPerms
import studio.sculk.onFailure
import studio.sculk.onSuccess
import studio.sculk.paper.publishService
import studio.sculk.paper.purchase
import studio.sculk.paper.ref
import studio.sculk.paper.withEntity
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import studio.sculk.placeholder.PlaceholderArgument
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholderapi.PlaceholderAlias
import studio.sculk.placeholderapi.PlaceholderApiBridge
import studio.sculk.placeholderapi.placeholderApi
import studio.sculk.spark.TpsWindow
import studio.sculk.spark.serverMetrics
import studio.sculk.text.Text
import studio.sculk.text.send
import studio.sculk.vault.economy
import studio.sculk.vault.toBalance
import studio.sculk.votifier.paper.votes
import studio.sculk.votifier.testing.FakeVotes
import studio.sculk.worldedit.PasteOptions
import studio.sculk.worldedit.worldEdit
import java.math.BigDecimal
import java.util.UUID
import kotlin.time.Duration.Companion.days

internal val playerId: UUID get() = unreachable()
internal val id: UUID get() = unreachable()
internal val buyer: UUID get() = unreachable()
internal val seller: UUID get() = unreachable()
internal val price: BigDecimal get() = unreachable()
internal val placeholders: PlaceholderRegistry get() = unreachable()
internal val text: Text get() = unreachable()
internal val items: CustomItems get() = unreachable()
internal val target: Location get() = unreachable()

/** The plugin's config.yml: `reward` is an item id an operator writes. */
internal data class Settings(val reward: String = "diamond")

internal val settings: ConfigFile<Settings> get() = unreachable()

internal interface Rewards {
    fun reload(items: CustomItems)
}

internal val rewards: Rewards get() = unreachable()

/** The API a plugin offers others, and its implementation. */
interface VotesApi

internal interface Database

internal class VotesService(database: Database) : VotesApi

internal val database: Database get() = unreachable()

internal val papi: PlaceholderApiBridge get() = unreachable()

/** A player's stored vote count, read without the player online. */
internal fun storedVotes(player: UUID): Int = unreachable()

/** A plugin's own points, one row per player. */
internal interface PointsTable {
    /** Subtracts [amount] in one guarded update when the row holds that many; false when it does not. */
    suspend fun spend(player: UUID, amount: Long): Boolean

    suspend fun add(player: UUID, amount: Long)

    suspend fun points(player: UUID): Long
}

internal val pointsTable: PointsTable get() = unreachable()

/** A field of the entry at [rank] of a vote leaderboard for [period]. */
internal fun topEntry(period: String, rank: Int, field: String): String = unreachable()

/** The vote shop of "Purchases with your own steps": its ledger, one of its entries and the reward engine. */
class ShopEntry(val reward: String)

internal interface ShopLedger {
    suspend fun chargeAndRecord(buyer: UUID, entry: ShopEntry): SculkResult<Long>

    suspend fun refund(receipt: Long): SculkResult<Unit>
}

internal interface RewardEngine {
    suspend fun deliver(player: UUID, reward: String): SculkResult<Unit>
}

internal val shop: ShopLedger get() = unreachable()
internal val rewardEngine: RewardEngine get() = unreachable()
