package studio.sculk.effect

import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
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
     * key: one that makes the range [amount] blocks ([WaypointRanges]), or with [multiply] one that
     * multiplies the total by `1 + amount`. False when the entity has no such attribute.
     */
    public fun modifyRange(entity: LivingEntity, key: NamespacedKey, amount: Double, multiply: Boolean): Boolean

    /** Removes the modifier [key] from [entity]'s waypoint transmit range, if it has one. */
    public fun unmodifyRange(entity: LivingEntity, key: NamespacedKey)
}

/** The arithmetic of a waypoint's range, apart from the attribute it is written to. */
@SculkInternal
public object WaypointRanges {
    /**
     * What a modifier of `ADD_NUMBER` must add for an attribute of base value [base] to come to
     * [target] beside [modifiers]. Minecraft adds the added numbers to the base and then multiplies,
     * so the factors are divided out. A modifier that multiplies by zero, as Sculk's own hide and
     * Minecraft's for a sneaking player, keeps taking the entity off the bar and is not counted.
     */
    public fun amountFor(target: Double, base: Double, modifiers: Collection<AttributeModifier>): Double {
        fun amounts(operation: AttributeModifier.Operation) = modifiers.filter { it.operation == operation }.map { it.amount }
        val factors = amounts(AttributeModifier.Operation.MULTIPLY_SCALAR_1).map { 1.0 + it } +
            (1.0 + amounts(AttributeModifier.Operation.ADD_SCALAR).sum())
        val factor = factors.filter { it != 0.0 }.fold(1.0, Double::times)
        return target / factor - (base + amounts(AttributeModifier.Operation.ADD_NUMBER).sum())
    }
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
