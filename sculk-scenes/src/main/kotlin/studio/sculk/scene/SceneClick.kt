package studio.sculk.scene

import org.bukkit.entity.Player
import org.bukkit.inventory.EquipmentSlot
import studio.sculk.annotation.SculkExperimental

/**
 * [player] hit or used interaction node [node] of [scene]. [hand] is the hand used, null for a hit.
 * A handler receives it on [player]'s own thread, where the player may be touched.
 */
@SculkExperimental
public class SceneClick(
    public val scene: Scene,
    public val node: String,
    public val player: Player,
    public val action: Action,
    public val hand: EquipmentSlot?,
) {
    /** What the player did. */
    @SculkExperimental
    public enum class Action {
        /** A left click. */
        ATTACK,

        /** A right click. */
        INTERACT,
    }

    override fun toString(): String = "SceneClick(${player.name} ${action.name.lowercase()} '$node', $hand)"
}
