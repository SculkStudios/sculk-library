package studio.sculk.itest.bot

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.EntityMetadata
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PositionElement
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundAddEntityPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundEntityPositionSyncPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundRemoveEntitiesPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEntityDataPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundTeleportEntityPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockUpdatePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSectionBlocksUpdatePacket
import java.util.Optional

/**
 * Blocks and entities of every type as the client receives them, for the packets suite (ADR-0039).
 * It reports, without consuming any packet:
 *
 * - `BLOCK x y z state` for each block a block or section update changes, `state` the global id;
 * - `ENTITY id type x y z` when any entity is added, `type` its MCProtocolLib name such as `ARMOR_STAND`;
 * - `ENTITYDATA id index=kind:value...` for metadata about an entity it saw added, kinds as in
 *   EntityWatch plus `name` (an optional component, empty when absent), `bool`, `pose` (its name) and
 *   `variant` (the registry id of a cat, wolf, frog, pig, cow or chicken variant);
 * - `ENTITYMOVE id x y z` after an absolute teleport or position sync;
 * - `ENTITYGONE id` when it is removed.
 */
internal class PacketWatch(private val emit: (List<String>) -> Unit) {
    private val plain = PlainTextComponentSerializer.plainText()
    private val known = HashMap<Int, DoubleArray>()

    fun received(packet: Packet) {
        when (packet) {
            is ClientboundBlockUpdatePacket -> block(packet.entry.position.x, packet.entry.position.y, packet.entry.position.z, packet.entry.block)
            is ClientboundSectionBlocksUpdatePacket -> packet.entries.forEach { block(it.position.x, it.position.y, it.position.z, it.block) }
            is ClientboundAddEntityPacket -> {
                known[packet.entityId] = doubleArrayOf(packet.x, packet.y, packet.z)
                emit(listOf("ENTITY", "${packet.entityId}", packet.type.name, "${packet.x}", "${packet.y}", "${packet.z}"))
            }
            is ClientboundSetEntityDataPacket -> if (packet.entityId in known) {
                emit(listOf("ENTITYDATA", "${packet.entityId}") + packet.metadata.mapNotNull(::entry))
            }
            is ClientboundTeleportEntityPacket -> known[packet.id]?.let { at ->
                val relative = packet.relatives.toSet()
                val to = packet.position
                moved(
                    packet.id,
                    if (PositionElement.X in relative) at[0] + to.x else to.x,
                    if (PositionElement.Y in relative) at[1] + to.y else to.y,
                    if (PositionElement.Z in relative) at[2] + to.z else to.z,
                )
            }
            is ClientboundEntityPositionSyncPacket -> packet.endPosition?.let { moved(packet.id, it.x, it.y, it.z) }
            is ClientboundRemoveEntitiesPacket -> packet.entityIds.forEach { if (known.remove(it) != null) emit(listOf("ENTITYGONE", "$it")) }
            else -> {}
        }
    }

    private fun block(x: Int, y: Int, z: Int, state: Int) = emit(listOf("BLOCK", "$x", "$y", "$z", "$state"))

    private fun moved(id: Int, x: Double, y: Double, z: Double) {
        if (id !in known) return
        known[id] = doubleArrayOf(x, y, z)
        emit(listOf("ENTITYMOVE", "$id", "$x", "$y", "$z"))
    }

    private fun entry(entry: EntityMetadata<*, *>): String? {
        val value = entry.value
        val shown = when (entry.type) {
            MetadataTypes.OPTIONAL_COMPONENT -> "name:" + ((value as Optional<*>).orElse(null) as Component?)?.let(plain::serialize).orEmpty()
            MetadataTypes.COMPONENT -> "text:" + plain.serialize(value as Component)
            MetadataTypes.BOOLEAN -> "bool:$value"
            MetadataTypes.BYTE -> "byte:$value"
            MetadataTypes.INT -> "int:$value"
            MetadataTypes.FLOAT -> "float:$value"
            MetadataTypes.POSE -> "pose:$value"
            MetadataTypes.CAT_VARIANT, MetadataTypes.WOLF_VARIANT, MetadataTypes.FROG_VARIANT,
            MetadataTypes.PIG_VARIANT, MetadataTypes.COW_VARIANT, MetadataTypes.CHICKEN_VARIANT,
            -> "variant:$value"
            else -> return null
        }
        return "${entry.id}=$shown"
    }
}
