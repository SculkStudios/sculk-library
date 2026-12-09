package docs.pages.guides_dialogs

import docs.given.unreachable
import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.bootstrap.PluginBootstrap
import kotlinx.coroutines.launch
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.annotation.SculkExperimental
import studio.sculk.dialog.DialogAfterAction
import studio.sculk.dialog.DialogPlacement
import studio.sculk.dialog.DialogSpec
import studio.sculk.dialog.Dialogs
import studio.sculk.dialog.dialog
import studio.sculk.dialog.registerDialog
import studio.sculk.dialog.testing.FakeDialog
import studio.sculk.item.item
import studio.sculk.task.getOrNull
import java.math.BigDecimal

// What the guide's prose says a plugin already holds.
val dialogs: Dialogs get() = unreachable()

data class Shop(val name: String) {
    fun buy(player: Player): Unit = unreachable()
}

interface Shops {
    fun save(player: Player, name: String?, open: Boolean, price: Float?, colour: String?)

    fun delete(shop: Shop)
}

val shops: Shops get() = unreachable()
val shop: Shop get() = unreachable()

interface Listings {
    fun add(player: Player, price: BigDecimal)
}

val listings: Listings get() = unreachable()

interface Rewards {
    fun claim(player: Player)
}

val rewards: Rewards get() = unreachable()

val starterKit: DialogSpec get() = unreachable()

object Forms {
    val rules: Key = Key.key("myplugin", "rules")
    val rulesDialog: DialogSpec get() = unreachable()
}

val rename: DialogSpec get() = unreachable()

interface Pets {
    fun name(player: Player): String
}

val pets: Pets get() = unreachable()
