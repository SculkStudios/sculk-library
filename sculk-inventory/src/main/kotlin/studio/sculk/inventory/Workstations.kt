package studio.sculk.inventory

import org.bukkit.entity.Player
import org.bukkit.inventory.MenuType
import org.bukkit.inventory.view.builder.LocationInventoryViewBuilder
import studio.sculk.annotation.SculkExperimental
import studio.sculk.text.Text

/**
 * A vanilla workstation a player can use without the block: the server runs it exactly as the block's own window,
 * recipes, costs and all, and hands back whatever is left in its slots when it closes, the player leaves or the
 * server stops. Every one exists on every supported version. The jukebox window of Paper 26.4 is not here yet.
 */
@SculkExperimental
public enum class Workstation(internal val type: MenuType.Typed<*, out LocationInventoryViewBuilder<*>>) {
    CRAFTING(MenuType.CRAFTING),
    ANVIL(MenuType.ANVIL),
    SMITHING(MenuType.SMITHING),
    GRINDSTONE(MenuType.GRINDSTONE),
    STONECUTTER(MenuType.STONECUTTER),
    LOOM(MenuType.LOOM),
    CARTOGRAPHY_TABLE(MenuType.CARTOGRAPHY_TABLE),

    /** Offers what the bookshelves around the player allow, as the table would where they stand. */
    ENCHANTING(MenuType.ENCHANTMENT),
}

/**
 * Opens [workstation] for [player] on their next tick, as a portable crafting table or anvil command would, in place
 * of what they have open. It stands where the player stands and stays open however far they walk. [title] is a
 * trusted template rendered by the menus' default theme with [values] as placeholders never parsed; null keeps the
 * vanilla title. Safe to call from a menu click handler, as the window never opens inside the click.
 *
 * ```kotlin
 * slot(13, item(Material.CRAFTING_TABLE) { name = "<primary>Workbench" }) { menus.openWorkstation(player, Workstation.CRAFTING) }
 * ```
 */
@SculkExperimental
public fun Menus.openWorkstation(player: Player, workstation: Workstation, title: String? = null, values: Map<String, Any?> = emptyMap()) {
    nextTick(player) {
        val builder = workstation.type.builder().checkReachable(false).location(player.location)
        title?.let { builder.title(Text.DEFAULT.render(it, values)) }
        player.openInventory(builder.build(player))
    }
}
