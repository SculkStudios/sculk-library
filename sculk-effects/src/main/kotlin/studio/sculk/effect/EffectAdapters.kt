package studio.sculk.effect

import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkInternal
import studio.sculk.paper.PaperCapabilities
import studio.sculk.paper.PaperProbes

/** Paper's `PlayerPostEffects`, from Minecraft 26.3. Every call runs on the player's thread. */
@SculkInternal
public interface PostEffectAdapter {
    /** Appends [effect] to [player]'s list; false when it is already there. */
    public fun add(player: Player, effect: Key): Boolean

    /** Removes [effect] from [player]'s list; false when it was not there. */
    public fun remove(player: Player, effect: Key): Boolean
}

/** Paper's waypoint style, colour and range attributes, from Minecraft 1.21.11 here. Entity's thread. */
@SculkInternal
public interface WaypointAdapter {
    /** The key of [entity]'s waypoint icon style. */
    public fun style(entity: LivingEntity): Key

    /** [entity]'s waypoint colour, or null when the client picks one. */
    public fun color(entity: LivingEntity): Color?

    /** Sets [entity]'s waypoint icon style to [style]. */
    public fun setStyle(entity: LivingEntity, style: Key)

    /** Sets [entity]'s waypoint colour, or lets the client pick one when [color] is null. */
    public fun setColor(entity: LivingEntity, color: Color?)

    /**
     * Puts a transient modifier [key] on [entity]'s waypoint transmit range, replacing one with that
     * key: [amount] added, or with [multiply] the total multiplied by `1 + amount`. False when the
     * entity has no such attribute.
     */
    public fun modifyRange(entity: LivingEntity, key: NamespacedKey, amount: Double, multiply: Boolean): Boolean

    /** Removes the modifier [key] from [entity]'s waypoint transmit range, if it has one. */
    public fun unmodifyRange(entity: LivingEntity, key: NamespacedKey)
}

/**
 * Loads each adapter by name after probing for every type and member it links against, so an adapter
 * compiled against the newest anchor is never linked on a server without them.
 */
internal object EffectAdapters {
    private const val POST_EFFECTS = "studio.sculk.effect.adapter.PaperPostEffectAdapter"
    private const val WAYPOINTS = "studio.sculk.effect.adapter.PaperWaypointAdapter"

    fun postEffects(): PostEffectAdapter? = PaperProbes.loadIf(
        PaperProbes.has(PaperCapabilities.POST_EFFECTS) && PaperProbes.methodExists(Player::class.java, "postEffects"),
        PostEffectAdapter::class,
        POST_EFFECTS,
    )

    fun waypoints(): WaypointAdapter? = PaperProbes.loadIf(
        PaperProbes.methodExists(LivingEntity::class.java, "setWaypointColor", Color::class.java) &&
            PaperProbes.methodExists(LivingEntity::class.java, "setWaypointStyle", Key::class.java) &&
            PaperProbes.fieldExists(Attribute::class.java, "WAYPOINT_TRANSMIT_RANGE"),
        WaypointAdapter::class,
        WAYPOINTS,
    )
}
