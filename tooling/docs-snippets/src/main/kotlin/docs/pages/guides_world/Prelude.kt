package docs.pages.guides_world

import docs.given.unreachable
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.WeatherType
import org.bukkit.World
import org.bukkit.WorldType
import org.bukkit.block.BlockFace
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Vector
import studio.sculk.*
import studio.sculk.execution.WorldKey
import studio.sculk.world.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal val world: World get() = unreachable()
internal val worlds: Worlds get() = unreachable()
internal val edits: BlockEdits get() = unreachable()
internal val scope: ResourceScope get() = unreachable()

/** The plugin's own settings, read from its config file. */
internal class WorldSettings(val world: String, val rules: Map<String, String>)

internal val settings: WorldSettings get() = unreachable()
internal val arena: Location get() = unreachable()
internal val at: Location get() = unreachable()
internal val boss: LivingEntity get() = unreachable()
internal val origin: Location get() = unreachable()
internal val direction: Vector get() = unreachable()
internal val texturesValue: String get() = unreachable()
internal val x: Double get() = unreachable()
internal val y: Double get() = unreachable()
internal val z: Double get() = unreachable()

internal class Lobby(val scope: ResourceScope)

internal val lobby: Lobby get() = unreachable()
