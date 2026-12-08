package studio.sculk.presentation.packets

import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.packet.PacketItem
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.packet.PlayerListName
import studio.sculk.packet.Toast
import studio.sculk.packet.ToastFrame
import studio.sculk.paper.PaperRuntime
import studio.sculk.presentation.PaperTabListEntries
import studio.sculk.presentation.TabListEntries
import studio.sculk.presentation.ToastKind
import studio.sculk.presentation.Toasts
import studio.sculk.text.Text

/**
 * [Toasts] as a hidden advancement the client completes and forgets in one flush (ADR-0056): the
 * server, its advancement data and the player's saved progress never see it. From any thread.
 */
@SculkExperimental
public class PacketToasts(private val packets: Packets, private val text: Text = Text()) : Toasts {
    override fun show(player: Player, title: String, icon: ItemSpec, kind: ToastKind, values: Map<String, Any?>): SculkResult<Unit> {
        val frame = when (kind) {
            ToastKind.TASK -> ToastFrame.TASK
            ToastKind.GOAL -> ToastFrame.GOAL
            ToastKind.CHALLENGE -> ToastFrame.CHALLENGE
        }
        val toast = Toast(text.render(title, values), PacketItem(icon.create(text)), frame)
        return packets.send(player.uniqueId, toast)
    }

    /** Whether this server's packet backend can send toasts. */
    public val isAvailable: Boolean get() = packets.canSend(PacketType.TOAST)
}

/**
 * [TabListEntries] with per-viewer names, sent as list-name packets to the one viewer; the rest goes
 * through Paper's API as [PaperTabListEntries]. A name Paper sends later, for any reason, replaces a
 * per-viewer one: set them again after changing a player's list name.
 */
@SculkExperimental
public class PacketTabListEntries(runtime: PaperRuntime, private val packets: Packets) : TabListEntries by PaperTabListEntries(runtime) {
    override fun name(viewer: Player, target: Player, name: Component?): SculkResult<Unit> =
        packets.send(viewer.uniqueId, PlayerListName(target.uniqueId, name ?: target.playerListName()))
}
