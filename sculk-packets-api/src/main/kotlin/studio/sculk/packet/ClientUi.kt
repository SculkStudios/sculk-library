package studio.sculk.packet

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/** The frame a [Toast] is drawn in, and the sound it plays, as for an advancement of that kind. */
@SculkExperimental
public enum class ToastFrame {
    TASK,
    GOAL,
    CHALLENGE,
}

/**
 * An advancement toast in the corner of the client's screen. The backend sends a hidden advancement
 * the client has completed and removes it in the same flush, so the server holds no state and nothing
 * reaches the player's saved advancements (ADR-0056). Sent only.
 */
@SculkExperimental
public class Toast(public val title: Component, public val icon: PacketItem, public val frame: ToastFrame = ToastFrame.TASK) :
    ClientboundPacket {
    override val type: PacketType<Toast> get() = PacketType.TOAST

    override fun toString(): String = "Toast($title, $frame)"
}

/**
 * The tab list shows the entry [uuid] as [name], or as its profile name when null, to this viewer
 * only. The server sends every viewer its own display name again whenever the player's list name
 * changes, which replaces this one. Sent only.
 */
@SculkExperimental
public data class PlayerListName(public val uuid: UUID, public val name: Component?) : ClientboundPacket {
    override val type: PacketType<PlayerListName> get() = PacketType.PLAYER_LIST_NAME
}
