package studio.sculk.itest.bot

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.cloudburstmc.math.vector.Vector3i
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.data.game.PlayerListEntryAction
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerInfoUpdatePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundUpdateAdvancementsPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetContentPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetSlotPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundSetPlayerInventoryPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundOpenBookPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundOpenSignEditorPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundSignUpdatePacket

/**
 * Signs, books, toasts and tab list entries as a client sees them. It reports:
 *
 * - `SIGNEDITOR x y z` when the server opens a sign editor; [sign] then answers it as Done would;
 * - `OPENBOOK hand title pages` when a book opens, from the last written book the server put in a slot;
 * - `ADVANCEMENT id toast title` for each advancement added, `ADVANCEMENTGONE id` for each removed;
 * - `TABNAME uuid text`, `TABORDER uuid order`, `TABLISTED uuid listed` for each entry update of that kind.
 *
 * It only watches, so other watchers still see every packet.
 */
internal class UiWatch(private val send: (Packet) -> Unit, private val emit: (List<String>) -> Unit) {
    private val plain = PlainTextComponentSerializer.plainText()

    @Volatile private var sign: Vector3i? = null

    @Volatile private var book: List<String> = listOf("", "0")

    fun received(packet: Packet) {
        when (packet) {
            is ClientboundOpenSignEditorPacket -> {
                sign = packet.position
                emit(listOf("SIGNEDITOR", "${packet.position.x}", "${packet.position.y}", "${packet.position.z}"))
            }
            // The server puts the book in the hand as a slot update of whichever kind its version sends.
            is ClientboundContainerSetSlotPacket -> remember(packet.item)
            is ClientboundSetPlayerInventoryPacket -> remember(packet.contents)
            is ClientboundContainerSetContentPacket -> packet.items.forEach(::remember)
            is ClientboundOpenBookPacket -> emit(listOf("OPENBOOK", "${packet.hand}") + book)
            is ClientboundUpdateAdvancementsPacket -> {
                packet.advancements.forEach { advancement ->
                    val display = advancement.displayData
                    emit(listOf("ADVANCEMENT", advancement.id, "${display?.isShowToast ?: false}", display?.title?.let(plain::serialize).orEmpty()))
                }
                packet.removedAdvancements.forEach { emit(listOf("ADVANCEMENTGONE", it)) }
            }
            is ClientboundPlayerInfoUpdatePacket -> packet.entries.forEach { entry ->
                val id = "${entry.profileId}"
                if (PlayerListEntryAction.UPDATE_DISPLAY_NAME in packet.actions) {
                    emit(listOf("TABNAME", id, entry.displayName?.let(plain::serialize).orEmpty()))
                }
                if (PlayerListEntryAction.UPDATE_LIST_ORDER in packet.actions) emit(listOf("TABORDER", id, "${entry.listOrder}"))
                if (PlayerListEntryAction.UPDATE_LISTED in packet.actions) emit(listOf("TABLISTED", id, "${entry.isListed}"))
            }
        }
    }

    private fun remember(item: ItemStack?) {
        item?.dataComponentsPatch?.get(DataComponentTypes.WRITTEN_BOOK_CONTENT)?.let { book = listOf(it.title.raw, "${it.pages.size}") }
    }

    /** Closes the open sign editor with [lines], as the client does on Done or Escape. */
    fun sign(lines: List<String>) {
        val at = sign ?: return emit(listOf("ERROR", "no sign editor is open"))
        sign = null
        send(ServerboundSignUpdatePacket(at, List(4) { lines.getOrNull(it).orEmpty() }, true))
    }
}
