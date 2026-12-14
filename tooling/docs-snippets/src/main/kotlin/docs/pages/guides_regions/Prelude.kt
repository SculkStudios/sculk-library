package docs.pages.guides_regions

import docs.given.unreachable
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.entity.Player
import studio.sculk.event.listen
import studio.sculk.event.observe
import studio.sculk.execution.WorldKey
import studio.sculk.region.Cuboid
import studio.sculk.region.Cylinder
import studio.sculk.region.Region
import studio.sculk.region.RegionEntered
import studio.sculk.region.RegionFlag
import studio.sculk.region.RegionLeft
import studio.sculk.region.Regions
import studio.sculk.region.Selections
import studio.sculk.text.send
import java.util.UUID

internal val BUILD: RegionFlag<Boolean> get() = unreachable()
internal val PVP: RegionFlag<Boolean> get() = unreachable()
internal val GREETING: RegionFlag<String> get() = unreachable()
internal val overworld: WorldKey get() = unreachable()
internal val regions: Regions get() = unreachable()
internal val selections: Selections get() = unreachable()
internal val arena: Region get() = unreachable()
internal val pit: Cylinder get() = unreachable()
internal val fighting: Set<UUID> get() = unreachable()
internal val matchRunning: Boolean get() = unreachable()
