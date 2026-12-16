package studio.sculk.effect

import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.entity.LivingEntity
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/** How a waypoint draws on the locator bar, by its key in the client's `waypoint_style` resources. */
@SculkExperimental
public class WaypointStyle(key: Key) {
    public val key: Key = Key.key(key.namespace(), key.value())

    override fun equals(other: Any?): Boolean = other is WaypointStyle && other.key == key

    override fun hashCode(): Int = key.hashCode()

    override fun toString(): String = key.asString()

    @SculkExperimental
    public companion object {
        /** The round dot every player shows as. */
        public val DEFAULT: WaypointStyle = WaypointStyle(Key.key("default"))

        /** The bow-tie marker. */
        public val BOWTIE: WaypointStyle = WaypointStyle(Key.key("bowtie"))

        /** The style [text] names, `minecraft:` when it has no namespace, or [SculkFailure.InvalidInput] for a malformed key. */
        public fun parse(text: String): SculkResult<WaypointStyle> = keyOrNull(text)?.let { SculkResult.success(WaypointStyle(it)) }
            ?: SculkFailure.InvalidInput("waypoint style", "a key such as minecraft:bowtie", "'$text'")
    }
}

/**
 * An entity on the locator bar: drawn in [style] and [color] (null for the colour Minecraft derives
 * from the entity's id), to players within [range] blocks whose own receive range reaches it.
 */
@SculkExperimental
public data class WaypointSpec(
    public val style: WaypointStyle = WaypointStyle.DEFAULT,
    public val color: Color? = null,
    public val range: Double = MAX_RANGE,
) {
    init {
        require(range.isFinite() && range > 0.0 && range <= MAX_RANGE) {
            "a waypoint's range is above 0 and at most $MAX_RANGE, not $range"
        }
    }

    @SculkExperimental
    public companion object {
        /** The largest waypoint range Minecraft allows, the one players have: further than any world. */
        public const val MAX_RANGE: Double = 6.0E7
    }
}

/**
 * Entities on the locator bar (Minecraft 1.21.6 and later), through Paper's waypoint style and
 * colour and the waypoint range attributes. Players are waypoints already; any other living entity
 * becomes one while [show] holds, and [hide] takes any entity, players included, off every bar.
 *
 * Ranges are changed with transient attribute modifiers, which Minecraft never saves, so a waypoint
 * ends with the server at the latest. Style and colour are saved with the entity, so Sculk puts the
 * previous ones back when the last show of an entity closes. Hiding wins over showing.
 *
 * Waypoints at a position rather than an entity have no Paper API; they need the packet module.
 * Thread-safe; changes reach the entity on its own thread within a tick. Where the server's API has
 * no waypoints (1.21.4 here), and on Folia, whose locator bar tracks nothing, [isAvailable] is false
 * and every call returns [SculkFailure.UnsupportedCapability].
 */
@SculkExperimental
public interface Waypoints {
    /** Whether this server can change waypoints. */
    public val isAvailable: Boolean

    /**
     * Shows [entity] on the locator bar as [waypoint] until the handle closes. A later show of the same
     * entity replaces it; closing the earlier handle then does nothing. The waypoint's range replaces the
     * entity's own, also a player's, which reaches everywhere; another plugin's range modifiers are
     * counted in as they are at that moment, and one that changes later changes the range with it.
     */
    public fun show(entity: LivingEntity, waypoint: WaypointSpec = WaypointSpec()): SculkResult<SculkHandle>

    /** Takes [entity] off every locator bar until the handle closes; with several hides, until the last closes. */
    public fun hide(entity: LivingEntity): SculkResult<SculkHandle>
}
