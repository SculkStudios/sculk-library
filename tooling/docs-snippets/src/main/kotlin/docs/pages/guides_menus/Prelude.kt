package docs.pages.guides_menus

import docs.given.unreachable
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.config.ConfigFile
import studio.sculk.getOrElse
import studio.sculk.inventory.BrokenItems
import studio.sculk.inventory.MenuConfig
import studio.sculk.inventory.MenuInput
import studio.sculk.inventory.MenuItemConfig
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuLeaveReason
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.Menus
import studio.sculk.inventory.SlotMenuConfig
import studio.sculk.inventory.Workstation
import studio.sculk.inventory.confirm
import studio.sculk.inventory.menu
import studio.sculk.inventory.menuFrom
import studio.sculk.inventory.openWorkstation
import studio.sculk.inventory.pickAmount
import studio.sculk.inventory.pickOne
import studio.sculk.inventory.signPrompt
import studio.sculk.inventory.tabMenu
import studio.sculk.inventory.testing.FakeMenu
import studio.sculk.inventory.textPrompt
import studio.sculk.inventory.tradeMenu
import studio.sculk.item.CustomItems
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.prompt.BedrockMode
import studio.sculk.prompt.Prompts
import studio.sculk.prompt.show
import studio.sculk.task.getOrNull
import studio.sculk.testkit.paper.FakePlayer
import java.util.UUID

// What the guide's prose says a plugin already holds.
val menus: Menus get() = unreachable()
val registry: PlaceholderRegistry get() = unreachable()

data class Shop(val name: String)

interface Shops {
    fun rename(player: Player, name: String): Shop
}

val shops: Shops get() = unreachable()

interface Bank {
    fun pay(player: Player, coins: Int)

    fun deposit(player: Player, amount: String)
}

val bank: Bank get() = unreachable()

data class Listing(val id: Int, val icon: ItemSpec)

data class Offer(val icon: ItemSpec)

interface Listings {
    fun current(): List<Listing>
}

val listings: Listings get() = unreachable()
val offers: List<Offer> get() = unreachable()

fun buy(player: Player, listing: Listing): Unit = unreachable()

fun buy(player: Player, offer: Offer): Unit = unreachable()

val upArrow: ItemSpec get() = unreachable()
val downArrow: ItemSpec get() = unreachable()
val previousArrow: ItemSpec get() = unreachable()
val nextArrow: ItemSpec get() = unreachable()
val soldOut: ItemSpec get() = unreachable()
val redGlass: ItemSpec get() = unreachable()
val orangeGlass: ItemSpec get() = unreachable()
val yellowGlass: ItemSpec get() = unreachable()

data class Wallet(val coins: Int) {
    fun buy(): Wallet = unreachable()

    fun sell(): Wallet = unreachable()
}

@Serializable
data class ShopSettings(val shop: MenuConfig = MenuConfig())

val settings: ConfigFile<ShopSettings> get() = unreachable()

data class Category(val name: String, val icon: ItemSpec, val children: List<Category>)

data class Crate(val opensAt: Long)

val rewards: MenuSpec<Crate> get() = unreachable()

data class Home(val name: String, val icon: ItemSpec)

interface Homes {
    fun delete(home: Home)
}

val homes: Homes get() = unreachable()

data class Kit(val icon: ItemSpec)

interface Kits {
    val all: List<Kit>

    fun give(player: Player, kit: Kit, amount: Int)
}

val kits: Kits get() = unreachable()

val prices: Map<Material, Int> get() = unreachable()

val shop: MenuSpec<Int> get() = unreachable()

/** Reads a golden file of the test's resources. */
fun golden(name: String): String = unreachable()

data class Reel(val stopped: Boolean, val delay: Int, val icon: ItemSpec) {
    fun step(): Reel = unreachable()

    fun present(player: Player): Unit = unreachable()
}

val tickSound: Sound get() = unreachable()

data class Stake(val coins: Int)

interface Stakes {
    suspend fun refund(player: UUID, coins: Int)
}

val stakes: Stakes get() = unreachable()

val rubyConfig: MenuItemConfig get() = unreachable()

data class Spins(val left: Int) {
    fun spent(): Spins = unreachable()
}

interface Wheel {
    suspend fun spin(player: Player): String?
}

val wheel: Wheel get() = unreachable()
val wheelIcon: ItemSpec get() = unreachable()

@Serializable
data class VoteSettings(val vote: SlotMenuConfig = SlotMenuConfig())

val voteSettings: ConfigFile<VoteSettings> get() = unreachable()

val prompts: Prompts get() = unreachable()

/** The scope `runTest` gives a test. */
val testScope: CoroutineScope get() = unreachable()

/** The marker of the section before, as the plugin keeps it. */
val broken: BrokenItems get() = unreachable()
