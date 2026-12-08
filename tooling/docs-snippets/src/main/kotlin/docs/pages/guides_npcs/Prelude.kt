package docs.pages.guides_npcs

import docs.given.unreachable
import kotlinx.serialization.Serializable
import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.Material
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.config.ConfigFile
import studio.sculk.getOrElse
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.Menus
import studio.sculk.npc.NpcConfig
import studio.sculk.npc.NpcSpec
import studio.sculk.npc.NpcText
import studio.sculk.npc.Npcs
import studio.sculk.npc.npc
import studio.sculk.npc.npcActions
import studio.sculk.npc.npcFrom
import studio.sculk.npc.packets.packetNpcs
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

// What the guide's prose says a plugin already holds.
val npcs: Npcs get() = unreachable()
val guide: NpcSpec get() = unreachable()
val spawnPoint: Location get() = unreachable()
val guideSkinOwner: UUID get() = unreachable()
val menus: Menus get() = unreachable()

data class BankState(val page: Int = 0)

val bank: MenuSpec<BankState> get() = unreachable()
val guideMenu: MenuSpec<Unit> get() = unreachable()

@Serializable
data class NpcSettings(val guide: NpcConfig)

val settings: ConfigFile<NpcSettings> get() = unreachable()
