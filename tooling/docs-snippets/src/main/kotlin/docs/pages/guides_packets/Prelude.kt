package docs.pages.guides_packets

import docs.given.unreachable
import net.kyori.adventure.text.Component
import org.bukkit.World
import org.bukkit.entity.Entity
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.execution.WorldKey
import studio.sculk.getOrElse
import studio.sculk.packet.Billboard
import studio.sculk.packet.BlockChange
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.EntityValues
import studio.sculk.packet.PacketBlock
import studio.sculk.packet.PacketPriority
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.packet.packets
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.util.UUID

internal val packets: Packets get() = unreachable()
internal val world: World get() = unreachable()

internal interface Audit {
    fun record(viewer: UUID, command: String, cancelled: Boolean)
}

internal val audit: Audit get() = unreachable()
internal val boss: Entity get() = unreachable()
internal val spectators: Set<UUID> get() = unreachable()

internal fun openShop(viewer: UUID): Unit = unreachable()

/** Your plugin's packet code under test. */
internal interface OreHider {
    fun hideOres(packets: Packets, viewer: UUID)
}

internal val plugin: OreHider get() = unreachable()
internal val ore: BlockPosition get() = unreachable()
internal val stone: PacketBlock get() = unreachable()
internal val diamond: PacketBlock get() = unreachable()
