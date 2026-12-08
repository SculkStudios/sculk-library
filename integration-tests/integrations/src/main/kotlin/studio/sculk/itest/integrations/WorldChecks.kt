@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.integrations

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout
import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.item.CustomItemSource
import studio.sculk.item.CustomItems
import studio.sculk.item.ItemRef
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.withRegion
import studio.sculk.worldedit.Cuboid
import studio.sculk.worldedit.PasteOptions
import studio.sculk.worldedit.WorldEditEngine
import studio.sculk.worldedit.worldEdit
import java.nio.file.Files
import java.nio.file.Path

/**
 * The checks that need a world: CraftEngine's items, blocks and furniture through `sculk-items`, and
 * WorldEdit or FastAsyncWorldEdit edits. Everything happens in chunk 0, 0 of the first world, which
 * one region owns, at heights the flat world leaves empty.
 */
internal class WorldChecks(
    private val sculk: PaperRuntime,
    private val world: World,
    private val folder: Path,
    private val regionized: Boolean,
    private val results: MutableMap<String, String>,
) {
    private val key = WorldKey(world.key.asString())

    suspend fun craftEngine(source: CustomItemSource) {
        val loaded = CompletableDeferred<Unit>()
        val listening = source.onLoad(sculk.scope.resources) { loaded.complete(Unit) }
        // CraftEngine loads its content after the server starts, on its own schedule.
        withTimeout(180_000) { loaded.await() }
        listening.close()
        val ids = source.ids()
        record("craftengine-items-appear-once-its-load-event-fired", source.isLoaded && ids.isNotEmpty()) { "loaded ${source.isLoaded}, ${ids.size} ids" }

        val items = CustomItems()
        items.register(sculk.scope.resources, source)
        val id = ids.firstOrNull { it.value() == "topaz" } ?: ids.first()
        val stack = items.create(ItemRef.of(id), 3).getOrThrow()
        record("craftengine-an-item-is-created-and-identified-by-its-own-id", items.identify(stack) == id && stack.amount == 3 && items.matches(stack, ItemRef.of(id))) {
            "created $id, identified ${items.identify(stack)}, amount ${stack.amount}"
        }
        val diamond = items.create(ItemRef.parse("diamond").getOrThrow()).getOrThrow()
        record("craftengine-a-vanilla-reference-stays-vanilla", diamond.type == Material.DIAMOND && items.identify(diamond) == null) { "${diamond.type}" }
        val missing = items.create(Key.key("default", "sculk_itest_missing"))
        record("craftengine-an-unknown-id-is-invalid-input", missing is SculkFailure.InvalidInput) { "$missing" }

        world.getChunkAtAsync(0, 0).await()
        val blocks = requireNotNull(source.blocks) { "CraftEngine offers blocks" }
        val blockId = blocks.ids().firstOrNull { it.value() == "topaz_ore" } ?: blocks.ids().first()
        val spot = Location(world, 4.0, 150.0, 4.0)
        val placed = withRegion(spot) {
            val result = blocks.place(blockId, spot)
            val identified = blocks.identify(spot.block)
            val removed = blocks.remove(spot.block)
            Triple(result, identified, removed && blocks.identify(spot.block) == null)
        }
        record("craftengine-a-block-is-placed-identified-and-removed", placed.second == blockId && placed.third) { "place ${placed.first}, identified ${placed.second}, removed ${placed.third}" }

        val furniture = requireNotNull(source.furniture) { "CraftEngine offers furniture" }
        val furnitureId = furniture.ids().firstOrNull { it.value() == "bench" } ?: furniture.ids().first()
        val seat = Location(world, 10.0, 150.0, 10.0)
        val furnished = withRegion(seat) {
            val entity = furniture.place(furnitureId, seat).getOrThrow()
            val identified = furniture.identify(entity)
            identified to furniture.remove(entity)
        }
        record("craftengine-furniture-is-placed-identified-and-removed", furnished.first == furnitureId && furnished.second) { "identified ${furnished.first}, removed ${furnished.second}" }
    }

    suspend fun worldEdit(expected: WorldEditEngine) {
        val edit = worldEdit(sculk).getOrThrow()
        record("worldedit-reports-its-engine", edit.engine == expected) { "engine ${edit.engine}, expected $expected" }
        world.getChunkAtAsync(0, 0).await()

        val box = Cuboid(key, 0, 100, 0, 2, 101, 1)
        val filled = edit.fill(box, Material.STONE.createBlockData()).getOrThrow()
        edit.fill(Cuboid(key, 2, 100, 0, 2, 100, 0), Material.GOLD_BLOCK.createBlockData()).getOrThrow()
        val stone = types(box)
        record("worldedit-fills-a-cuboid", filled.blocksChanged == 12 && stone.count { it == Material.STONE } == 11 && Material.GOLD_BLOCK in stone) {
            "changed ${filled.blocksChanged}, types $stone"
        }

        val file = folder.resolve("schematics/itest.schem")
        edit.save(edit.copy(box).getOrThrow(), file).getOrThrow()
        val loaded = edit.load(file).getOrThrow()
        record("worldedit-saves-and-loads-a-schematic", loaded.width == 3 && loaded.height == 2 && loaded.length == 2) {
            "${loaded.width}x${loaded.height}x${loaded.length}"
        }

        // A clockwise quarter turn sends the gold corner, 2 east of the origin, 2 south of the paste point.
        val pasted = edit.paste(loaded, Location(world, 8.0, 100.0, 8.0), PasteOptions(quarterTurns = 1)).getOrThrow()
        val gold = withRegion(Location(world, 8.0, 100.0, 10.0)) { world.getBlockAt(8, 100, 10).type }
        val corner = withRegion(Location(world, 7.0, 101.0, 8.0)) { world.getBlockAt(7, 101, 8).type }
        record(
            "worldedit-pastes-turned-within-the-reported-bounds",
            pasted.bounds == Cuboid(key, 7, 100, 8, 8, 101, 10) && gold == Material.GOLD_BLOCK && corner == Material.STONE,
        ) { "bounds ${pasted.bounds}, gold spot $gold, corner $corner, changed ${pasted.blocksChanged}" }

        val garbage = folder.resolve("schematics/not-a-schematic.txt")
        Files.writeString(garbage, "not a schematic")
        val unknown = edit.load(garbage)
        record("worldedit-an-unknown-format-is-invalid-input", unknown is SculkFailure.InvalidInput) { "$unknown" }

        if (regionized) {
            val across = edit.fill(Cuboid(key, 0, 100, 0, 2048, 100, 0), Material.STONE.createBlockData())
            record("worldedit-a-folia-edit-across-regions-is-refused", across is SculkFailure.UnsupportedCapability) { "$across" }
        } else {
            results["worldedit-a-folia-edit-across-regions-is-refused"] = "SKIP Paper owns every chunk on the main thread"
        }

        edit.fill(box, Material.AIR.createBlockData()).getOrThrow()
        edit.fill(pasted.bounds, Material.AIR.createBlockData()).getOrThrow()
    }

    // Inline so that a detail may suspend; the same outcome passIf gives.
    private inline fun record(key: String, passed: Boolean, detail: () -> String) {
        results[key] = if (passed) "PASS" else "FAIL: ${detail()}"
    }

    private suspend fun types(box: Cuboid): List<Material> = withRegion(Location(world, box.minX.toDouble(), box.minY.toDouble(), box.minZ.toDouble())) {
        (box.minX..box.maxX).flatMap { x -> (box.minY..box.maxY).flatMap { y -> (box.minZ..box.maxZ).map { z -> world.getBlockAt(x, y, z).type } } }
    }
}
