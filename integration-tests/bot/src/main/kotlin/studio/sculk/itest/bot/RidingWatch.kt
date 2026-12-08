package studio.sculk.itest.bot

import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEntityLinkPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetPassengersPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockEntityDataPacket

/**
 * Riders, leashes and block entities as the client receives them, for the entity and world suites.
 * It reports, without consuming any packet:
 *
 * - `PASSENGERS vehicle ids` with the vehicle's entity id and its passengers' ids, `,`-separated,
 *   empty when it carries none;
 * - `LEASH entity holder`, the holder's id, or `-1` when the leash came off;
 * - `BLOCKENTITY x y z type nbt` for each block entity update, the type's MCProtocolLib name and its
 *   data on one line.
 */
internal class RidingWatch(private val emit: (List<String>) -> Unit) {
    fun received(packet: Packet) {
        when (packet) {
            is ClientboundSetPassengersPacket -> emit(listOf("PASSENGERS", "${packet.entityId}", packet.passengerIds.joinToString(",")))
            is ClientboundSetEntityLinkPacket -> emit(listOf("LEASH", "${packet.entityId}", "${packet.attachedToId}"))
            is ClientboundBlockEntityDataPacket -> emit(
                listOf(
                    "BLOCKENTITY",
                    "${packet.position.x}",
                    "${packet.position.y}",
                    "${packet.position.z}",
                    "${packet.type}",
                    "${packet.nbt}".replace('\n', ' ').replace('\t', ' '),
                ),
            )
            else -> {}
        }
    }
}
