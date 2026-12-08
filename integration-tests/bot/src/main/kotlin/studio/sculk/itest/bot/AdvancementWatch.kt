package studio.sculk.itest.bot

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundUpdateAdvancementsPacket

/**
 * Advancements as the client's advancement screen knows them. Reports `ADVANCEMENT id toast title` when the
 * server sends one (toast is whether it pops up; the title is last because it may hold spaces), `ADVANCEMENTPROGRESS id achieved/total` (criteria) when its progress changes, and
 * `ADVANCEMENTGONE id` when the server takes one away.
 */
class AdvancementWatch(private val emit: (List<String>) -> Unit) {
    private val plain = PlainTextComponentSerializer.plainText()

    fun received(packet: Packet) {
        if (packet !is ClientboundUpdateAdvancementsPacket) return
        packet.removedAdvancements.forEach { emit(listOf("ADVANCEMENTGONE", it)) }
        packet.advancements.forEach { advancement ->
            val display = advancement.displayData
            emit(listOf("ADVANCEMENT", advancement.id, "${display?.isShowToast ?: false}", display?.title?.let(plain::serialize).orEmpty()))
        }
        packet.progress.forEach { (id, criteria) ->
            val achieved = criteria.values.count { it >= 0 }
            emit(listOf("ADVANCEMENTPROGRESS", id, "$achieved/${criteria.size}"))
        }
    }
}
