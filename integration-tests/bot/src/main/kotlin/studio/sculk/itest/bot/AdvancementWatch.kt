package studio.sculk.itest.bot

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundUpdateAdvancementsPacket

/**
 * Advancements as the client's advancement screen knows them. Reports `ADVANCEMENT id title` when the
 * server sends one, `ADVANCEMENTPROGRESS id achieved/total` (criteria) when its progress changes, and
 * `ADVANCEMENTGONE id` when the server takes one away.
 */
class AdvancementWatch(private val emit: (List<String>) -> Unit) {
    private val plain = PlainTextComponentSerializer.plainText()

    fun received(packet: Packet) {
        if (packet !is ClientboundUpdateAdvancementsPacket) return
        packet.removedAdvancements.forEach { emit(listOf("ADVANCEMENTGONE", it)) }
        packet.advancements.forEach { advancement ->
            emit(listOf("ADVANCEMENT", advancement.id, advancement.displayData?.title?.let(plain::serialize).orEmpty()))
        }
        packet.progress.forEach { (id, criteria) ->
            val achieved = criteria.values.count { it >= 0 }
            emit(listOf("ADVANCEMENTPROGRESS", id, "$achieved/${criteria.size}"))
        }
    }
}
