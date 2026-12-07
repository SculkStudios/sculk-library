package studio.sculk.packet

import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * A waypoint on the client's locator bar that no entity carries (Minecraft 1.21.6 and later): sent
 * only, never decoded, like the scoreboard packets. The client keeps it, by [id], until it is
 * untracked or the player changes world; it never checks a range. [style] is a key of the client's
 * `waypoint_style` resources, [color] an `0xRRGGBB` colour or null for the one the client derives from
 * [id], and [position] the block it points at; null sends an empty waypoint, which is enough to untrack.
 */
@SculkExperimental
public data class TrackedWaypoint(
    public val action: Action,
    public val id: UUID,
    public val style: String = DEFAULT_STYLE,
    public val color: Int? = null,
    public val position: BlockPosition? = null,
) : ClientboundPacket {
    init {
        require(STYLE.matches(style)) { "A waypoint style is namespaced, like minecraft:bowtie, but was '$style'." }
        require(color == null || color in 0..0xFFFFFF) { "A waypoint colour is 0xRRGGBB, not $color." }
    }

    override val type: PacketType<TrackedWaypoint> get() = PacketType.TRACKED_WAYPOINT

    /** What happens to the waypoint on the client. */
    @SculkExperimental
    public enum class Action { TRACK, UNTRACK, UPDATE }

    @SculkExperimental
    public companion object {
        /** The round dot players show as. */
        public const val DEFAULT_STYLE: String = "minecraft:default"

        private val STYLE = Regex("[a-z0-9_.-]+:[a-z0-9_/.-]+")
    }
}
