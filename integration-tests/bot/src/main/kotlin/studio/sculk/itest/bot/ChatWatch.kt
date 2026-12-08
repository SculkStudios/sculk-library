package studio.sculk.itest.bot

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.cloudburstmc.nbt.NbtMap
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.packet.common.serverbound.ServerboundCustomClickActionPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundDisguisedChatPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerChatPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundSystemChatPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundChatPacket
import java.util.BitSet

/**
 * Player chat as a client sees and sends it. Reports `PLAYERCHAT text yellow`, a player's message as
 * displayed (the server's rendering when it sent one) and the `|`-separated text of its yellow parts;
 * and `CHATCLICK action value` for every click on a chat line, player or system, so a test can press
 * one. Commands: [say] sends unsigned chat, as an offline-mode client does; [click] sends a custom click.
 */
class ChatWatch(private val send: (Packet) -> Unit, private val emit: (List<String>) -> Unit) {
    private val plain = PlainTextComponentSerializer.plainText()

    // The server refuses chat whose timestamps go backwards.
    private var lastSent = 0L

    fun received(packet: Packet) {
        val shown = when (packet) {
            is ClientboundPlayerChatPacket -> packet.unsignedContent ?: Component.text(packet.content)
            is ClientboundDisguisedChatPacket -> packet.message
            is ClientboundSystemChatPacket -> if (packet.isOverlay) null else packet.content
            else -> null
        } ?: return
        if (packet !is ClientboundSystemChatPacket) {
            val yellow = flatten(shown).filter { it.color() == NamedTextColor.YELLOW }.joinToString("|") { plain.serialize(it) }
            emit(listOf("PLAYERCHAT", plain.serialize(shown), yellow))
        }
        flatten(shown).mapNotNull { it.clickEvent() }.distinct().forEach { click ->
            val value = when (val payload = click.payload()) {
                is ClickEvent.Payload.Custom -> payload.key().asString()
                is ClickEvent.Payload.Text -> payload.value()
                else -> payload.toString()
            }
            emit(listOf("CHATCLICK", ClickEvent.Action.NAMES.key(click.action()) ?: "?", value))
        }
    }

    fun say(text: String) {
        lastSent = maxOf(System.currentTimeMillis(), lastSent + 1)
        send(ServerboundChatPacket(text, lastSent, 0L, null, 0, BitSet(), 0))
    }

    fun click(key: String) = send(ServerboundCustomClickActionPacket(Key.key(key), NbtMap.EMPTY))

    private fun flatten(component: Component): List<Component> = listOf(component) + component.children().flatMap(::flatten)
}
