package studio.sculk.paper

import org.bukkit.entity.Player
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.economy.Balance
import studio.sculk.economy.UndeliveredPurchase
import studio.sculk.economy.purchase

/**
 * Charges [player] [price] from this balance and hands over what they bought with [deliver], on
 * [player]'s own thread, where the player and their inventory may be touched: the purchase every
 * [Balance] offers, for its account [Player.getUniqueId]. Call it from a coroutine in a Sculk scope, on
 * any thread. A refused withdrawal returns this balance's failure; a delivery that did not happen
 * returns an [UndeliveredPurchase] saying whether the price went back. Vault money is a balance through
 * `economy.toBalance()`.
 *
 * ```kotlin
 * // give, from sculk-items, drops what a full inventory has no room for; addItem would lose it.
 * val bought = economy.toBalance().purchase(player, price) { Inventories.give(player, sword) }
 * ```
 */
@SculkExperimental
public suspend fun <A : Any, T> Balance<A>.purchase(player: Player, price: A, deliver: () -> T): SculkResult<T> =
    purchase(player.uniqueId, player.ref, price, deliver)
