package docs.pages.guides_items

import docs.given.unreachable
import io.papermc.paper.datacomponent.DataComponentTypes
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.*
import studio.sculk.config.SculkConfig
import studio.sculk.execution.withAsync
import studio.sculk.item.*
import studio.sculk.pdc.PdcCodec
import studio.sculk.pdc.PdcKey
import studio.sculk.pdc.StoredLocation
import studio.sculk.pdc.read
import studio.sculk.pdc.write
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Path
import java.util.UUID
import javax.imageio.ImageIO

internal val blade: ItemSpec get() = unreachable()
internal val buckler: ItemSpec get() = unreachable()
internal val coin: ItemSpec get() = unreachable()
internal val stack: ItemStack get() = unreachable()
internal val seller: Player get() = unreachable()
internal val path: Path get() = unreachable()
internal val world: World get() = unreachable()
internal val items: CustomItems get() = unreachable()
internal val nexoSource: CustomItemSource get() = unreachable()
internal val logoFile: File get() = unreachable()

/** An item section another plugin saved, as a map. */
internal val section: Map<String, Any?> get() = unreachable()

/** The plugin's own renderer of a player's statistics, 128 by 128 pixels. */
internal fun statsImageFor(player: Player): BufferedImage = unreachable()
