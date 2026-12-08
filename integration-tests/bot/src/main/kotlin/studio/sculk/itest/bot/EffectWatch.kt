package studio.sculk.itest.bot

import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.BlockParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.ColorParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.DustParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.ItemParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.ParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.SculkChargeParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.ShriekParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.TrailParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.particle.VibrationParticleData
import org.geysermc.mcprotocollib.protocol.data.game.level.sound.CustomSound
import org.geysermc.mcprotocollib.protocol.data.game.level.sound.Sound
import org.geysermc.mcprotocollib.protocol.data.game.level.waypoint.Vec3iWaypointData
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundPostEffectsPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundSoundEntityPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelParticlesPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundMapItemDataPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSoundPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundTrackedWaypointPacket

/**
 * Particles, sounds, post effects and waypoints the client receives, for the effects suite
 * (ADR-0035). It reports:
 *
 * - `PARTICLE type x y z count data` for each particle packet: `type` is the particle's name such as
 *   `DUST`, `data` is `dust:rrggbb`, `color:aarrggbb`, `block:stateId`, `item:itemId`, `trail:rrggbb,ticks`,
 *   `vibration:ticks`, `shriek:delay`, `sculkcharge:roll` or empty;
 * - `SOUND name category volume pitch where range` for each sound: `name` without the `minecraft:`
 *   namespace, `where` is `x,y,z` for a sound at a place or `entity:id` for one attached to an entity,
 *   `range` the fixed range an inline sound event carries, or empty;
 * - `POSTEFFECTS keys`, the player's whole list of post effects, `,`-separated, empty when none;
 * - `WAYPOINT TRACK|UNTRACK|UPDATE uuid style color at` for each locator bar change, `color` as
 *   `rrggbb` or empty when Minecraft derives it, `at` as `x,y,z` for a waypoint at a block or empty.
 *
 * - `MAP id columnsxrows first distinct` for each map picture sent: the map id, the size of the
 *   changed area, its first colour byte and how many different colour bytes it holds.
 *
 * It only watches, so other watchers still see every packet.
 */
internal class EffectWatch(private val emit: (List<String>) -> Unit) {
    fun received(packet: Packet) {
        when (packet) {
            is ClientboundLevelParticlesPacket -> emit(
                listOf(
                    "PARTICLE",
                    packet.particle.type.name,
                    "${packet.x}",
                    "${packet.y}",
                    "${packet.z}",
                    "${packet.amount}",
                    data(packet.particle.data),
                ),
            )
            is ClientboundSoundPacket -> emit(
                listOf(
                    "SOUND",
                    name(packet.sound),
                    packet.category.name,
                    "${packet.volume}",
                    "${packet.pitch}",
                    "${packet.x},${packet.y},${packet.z}",
                    range(packet.sound),
                ),
            )
            is ClientboundSoundEntityPacket -> emit(
                listOf(
                    "SOUND",
                    name(packet.sound),
                    packet.category.name,
                    "${packet.volume}",
                    "${packet.pitch}",
                    "entity:${packet.entityId}",
                    range(packet.sound),
                ),
            )
            is ClientboundMapItemDataPacket -> packet.data?.let { map ->
                emit(listOf("MAP", "${packet.mapId}", "${map.columns}x${map.rows}", "${map.data.firstOrNull()}", "${map.data.toSet().size}"))
            }
            is ClientboundPostEffectsPacket -> emit(listOf("POSTEFFECTS", packet.postEffects.joinToString(",") { it.asString() }))
            is ClientboundTrackedWaypointPacket -> {
                val waypoint = packet.waypoint
                val color = waypoint.icon().color().map { "%06x".format(it and 0xFFFFFF) }.orElse("")
                val at = (waypoint.data() as? Vec3iWaypointData)?.vector()?.let { "${it.x},${it.y},${it.z}" } ?: ""
                emit(listOf("WAYPOINT", packet.operation.name, "${waypoint.uuid()}", waypoint.icon().style().asString(), color, at))
            }
        }
    }

    private fun name(sound: Sound): String = sound.name.removePrefix("minecraft:")

    // An inline sound event with a fixed range is sent with isNewSystem set.
    private fun range(sound: Sound): String = (sound as? CustomSound)?.takeIf { it.isNewSystem }?.let { "${it.range}" } ?: ""

    private fun data(data: ParticleData?): String = when (data) {
        is DustParticleData -> "dust:%06x".format(data.color and 0xFFFFFF)
        is ColorParticleData -> "color:%08x".format(data.color)
        is BlockParticleData -> "block:${data.blockState}"
        is ItemParticleData -> "item:${data.itemStack.id}"
        is TrailParticleData -> "trail:%06x,${data.duration()}".format(data.color() and 0xFFFFFF)
        is VibrationParticleData -> "vibration:${data.arrivalTicks}"
        is ShriekParticleData -> "shriek:${data.delay}"
        is SculkChargeParticleData -> "sculkcharge:${data.roll}"
        else -> ""
    }
}
