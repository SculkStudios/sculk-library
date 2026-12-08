package docs.pages.guides_hud

import docs.given.unreachable
import net.kyori.adventure.text.Component.empty
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.title.Title
import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.execution.EntityRef
import studio.sculk.execution.WorldKey
import studio.sculk.fold
import studio.sculk.item.item
import studio.sculk.packet.Packets
import studio.sculk.packet.ProfileTextures
import studio.sculk.packet.ScoreboardTeam
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.presentation.Books
import studio.sculk.presentation.HudLayout
import studio.sculk.presentation.Huds
import studio.sculk.presentation.NametagText
import studio.sculk.presentation.SidebarAlign
import studio.sculk.presentation.SidebarLine
import studio.sculk.presentation.SidebarSection
import studio.sculk.presentation.TabListEntries
import studio.sculk.presentation.ToastKind
import studio.sculk.presentation.hud
import studio.sculk.presentation.hudRules
import studio.sculk.presentation.packets.PacketBoards
import studio.sculk.presentation.packets.PacketTabLayout
import studio.sculk.presentation.packets.PacketToasts
import studio.sculk.presentation.packets.TabSlot
import studio.sculk.presentation.packets.packetBoards
import studio.sculk.presentation.testing.FakeHud
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import studio.sculk.text.Text
import java.time.Duration
import java.util.UUID

internal val huds: Huds get() = unreachable()
internal val placeholders: PlaceholderRegistry get() = unreachable()
internal val packets: Packets get() = unreachable()
internal val layout: HudLayout get() = unreachable()

internal val lobbyHud: HudLayout get() = unreachable()
internal val staffHud: HudLayout get() = unreachable()
internal val arenaHud: HudLayout get() = unreachable()

internal interface Arenas {
    fun isPlaying(player: Player): Boolean
}

internal val arenas: Arenas get() = unreachable()

internal interface GameEvents {
    fun isRunning(): Boolean
}

internal val events: GameEvents get() = unreachable()

internal val fadeIn: Duration get() = unreachable()
internal val stay: Duration get() = unreachable()
internal val fadeOut: Duration get() = unreachable()

internal fun isAlly(viewer: UUID?, target: UUID?): Boolean = unreachable()

/** Another online player. */
internal val viewer: Player get() = unreachable()

internal class Quest(val name: String)

internal val quest: Quest get() = unreachable()

/** A skin's textures value and signature, from Mojang's session server. */
internal val value: String get() = unreachable()
internal val signature: String get() = unreachable()

/** Two players and a world in a packet test. */
internal val alex: EntityRef get() = unreachable()
internal val steve: EntityRef get() = unreachable()
internal val world: WorldKey get() = unreachable()
