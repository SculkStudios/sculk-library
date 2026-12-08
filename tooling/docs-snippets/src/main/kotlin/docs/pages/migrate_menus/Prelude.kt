package docs.pages.migrate_menus

import docs.given.unreachable
import kotlinx.coroutines.launch
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import studio.sculk.execution.withAsync
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.Menus
import studio.sculk.inventory.menu
import studio.sculk.item.ItemSpec
import studio.sculk.item.item

// What the page's prose says a plugin already holds.
val menus: Menus get() = unreachable()

data class Offer(val name: String)

val offers: List<Offer> get() = unreachable()

fun icon(offer: Offer): ItemSpec = unreachable()

fun buy(player: Player, offer: Offer): Unit = unreachable()

data class ShopPage(val number: Int = 0)

val shop: MenuSpec<ShopPage> get() = unreachable()

fun shopFor(offers: List<Offer>): MenuSpec<ShopPage> = unreachable()

interface ShopDatabase {
    fun loadOffers(): List<Offer>
}

val shopDatabase: ShopDatabase get() = unreachable()

interface Shops {
    fun rename(player: Player, name: String)
}

val shops: Shops get() = unreachable()
