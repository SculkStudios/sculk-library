package docs.pages.guides_loot

import docs.given.unreachable
import org.bukkit.Material
import org.bukkit.loot.LootTables
import studio.sculk.*
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.loot.LootEntry
import studio.sculk.loot.LootRule
import studio.sculk.loot.testing.FakeLoot
import studio.sculk.random.PityRule
import studio.sculk.random.WeightedTable
import java.util.UUID
import kotlin.random.Random

internal val gem: ItemSpec get() = unreachable()
internal val vips: Set<UUID> get() = unreachable()
internal val rule: LootRule get() = unreachable()

/** A player's pity count, as the plugin stores it. */
internal fun storedPity(player: UUID): Int = unreachable()

internal fun savePity(player: UUID, count: Int): Unit = unreachable()

internal val wheel: WeightedTable<String> get() = unreachable()
