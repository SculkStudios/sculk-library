package studio.sculk.itest.bot

import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.data.game.PlayerListEntryAction
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType
import org.geysermc.mcprotocollib.protocol.data.game.scoreboard.TeamAction
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerInfoRemovePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerInfoUpdatePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundAddEntityPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundRemoveEntitiesPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundRotateHeadPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEntityDataPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEquipmentPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.scoreboard.ClientboundSetPlayerTeamPacket

/**
 * Player entities and player-list entries the client knows of, for packet NPCs (ADR-0047). It reports:
 *
 * - `PLAYERINFO uuid name listed textures` when an entry is added (textures empty without one),
 *   and `PLAYERINFOGONE uuid` when one is removed;
 * - `PLAYER id uuid x y z` when a player entity is added, `PLAYERGONE id` when it is removed;
 * - `PLAYERDATA id index=kind:value...` for its byte, pose and arm data;
 * - `PLAYEREQUIP id slot=itemId...` (0 for an empty slot) and `PLAYERHEAD id yaw`;
 * - `TEAMRULES member nameTagVisibility collisionRule` for each member of a team as it is created.
 *
 * It only watches, so other watchers still see every packet.
 */
internal class PlayerWatch(private val emit: (List<String>) -> Unit) {
    private val known = HashSet<Int>()

    fun received(packet: Packet) {
        when (packet) {
            is ClientboundPlayerInfoUpdatePacket -> if (PlayerListEntryAction.ADD_PLAYER in packet.actions) {
                packet.entries.forEach { entry ->
                    val profile = entry.profile
                    val textures = profile?.getProperty("textures")?.value.orEmpty()
                    emit(listOf("PLAYERINFO", "${entry.profileId}", profile?.name.orEmpty(), "${entry.isListed}", textures))
                }
            }
            is ClientboundPlayerInfoRemovePacket -> packet.profileIds.forEach { emit(listOf("PLAYERINFOGONE", "$it")) }
            is ClientboundAddEntityPacket -> if (packet.type == EntityType.PLAYER) {
                known += packet.entityId
                emit(listOf("PLAYER", "${packet.entityId}", "${packet.uuid}", "${packet.x}", "${packet.y}", "${packet.z}"))
            }
            is ClientboundSetEntityDataPacket -> if (packet.entityId in known) {
                val values = packet.metadata.mapNotNull { entry ->
                    when (entry.type) {
                        MetadataTypes.BYTE -> "${entry.id}=BYTE:${entry.value}"
                        MetadataTypes.POSE -> "${entry.id}=POSE:${entry.value}"
                        MetadataTypes.HUMANOID_ARM -> "${entry.id}=ARM:${entry.value}"
                        else -> null
                    }
                }
                if (values.isNotEmpty()) emit(listOf("PLAYERDATA", "${packet.entityId}") + values)
            }
            is ClientboundSetEquipmentPacket -> if (packet.entityId in known) {
                emit(listOf("PLAYEREQUIP", "${packet.entityId}") + packet.equipment.map { "${it.slot}=${it.item?.id ?: 0}" })
            }
            is ClientboundRotateHeadPacket -> if (packet.entityId in known) emit(listOf("PLAYERHEAD", "${packet.entityId}", "${packet.headYaw}"))
            is ClientboundRemoveEntitiesPacket -> packet.entityIds.forEach { if (known.remove(it)) emit(listOf("PLAYERGONE", "$it")) }
            is ClientboundSetPlayerTeamPacket -> if (packet.action == TeamAction.CREATE) {
                packet.players.orEmpty().filterNotNull().forEach { member ->
                    emit(listOf("TEAMRULES", member, "${packet.nameTagVisibility}", "${packet.collisionRule}"))
                }
            }
        }
    }
}
