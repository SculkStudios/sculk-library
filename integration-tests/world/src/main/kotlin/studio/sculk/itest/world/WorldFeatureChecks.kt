@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.world

import kotlin.time.Duration.Companion.minutes
import org.bukkit.WeatherType
import studio.sculk.world.PlayerViews
import studio.sculk.world.Explosions
import studio.sculk.world.WorldWeather
import studio.sculk.world.Weathers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.WorldType
import org.bukkit.block.BlockFace
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.util.Vector
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.execution.delayTicks
import studio.sculk.execution.getOrNull
import studio.sculk.execution.withAsync
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.regionBatch
import studio.sculk.paper.withEntity
import studio.sculk.paper.withRegion
import studio.sculk.runtime.PlatformInfo
import studio.sculk.world.BatchCancelled
import studio.sculk.world.Blocks
import studio.sculk.world.ageOrNull
import studio.sculk.world.facingOrNull
import studio.sculk.world.isRipe
import studio.sculk.world.ripened
import studio.sculk.world.waterloggedOrNull
import studio.sculk.world.withFacing
import studio.sculk.world.withWaterlogged
import studio.sculk.world.BatchOptions
import studio.sculk.world.BlockBox
import studio.sculk.world.BlockEdits
import studio.sculk.world.BorderSpec
import studio.sculk.world.ChunkArea
import studio.sculk.world.ChunkPosition
import studio.sculk.world.RayOptions
import studio.sculk.world.RayResult
import studio.sculk.world.RayTargets
import studio.sculk.world.RayTraces
import studio.sculk.world.WorldBorders
import studio.sculk.world.WorldKeys
import studio.sculk.world.WorldSpec
import studio.sculk.world.WorldStorage
import studio.sculk.world.WorldUnloadRefused
import studio.sculk.world.Worlds
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/**
 * Batches, chunk tickets, world keys and storage, borders, ray tracing and world lifecycle on a real
 * server (ADR-0045). Each check reports through [verdict] and leaves the world as it found it where
 * it can.
 */
internal class WorldFeatureChecks(
    private val sculk: PaperRuntime,
    private val server: Server,
    private val joined: CompletableDeferred<Player>,
    private val verdict: suspend (String, suspend () -> Pair<Boolean, String>) -> Unit,
) {
    private val plugin: Plugin = sculk.plugin
    private val worlds = Worlds(sculk)
    private val kind = sculk.platform.kind
    private val overworld: World get() = server.worlds.first()
    private val overworldKey: WorldKey get() = WorldKeys.of(overworld)

    suspend fun run() {
        keys()
        storage()
        tickets()
        batches()
        borders()
        rays()
        blocks()
        lifecycle()
        withPlayer()
    }

    private suspend fun keys() = verdict("worlds-are-found-by-key-and-by-name") {
        val all = server.worlds
        val described = all.joinToString { "${it.name}=${it.key.asString()}" }
        val byKey = all.all { WorldKeys.resolve(it.key.asString()).getOrNull() == it && WorldKeys.world(WorldKeys.of(it)) == it }
        val byName = all.all { WorldKeys.resolve(it.name).getOrNull() == it }
        val folders = listOf("world" to WorldKeys.OVERWORLD, "world_nether" to WorldKeys.THE_NETHER, "world_the_end" to WorldKeys.THE_END)
            .all { (name, key) -> WorldKeys.world(key)?.let { WorldKeys.resolve(name).getOrNull() == it } ?: true }
        val ok = byKey &&
            byName &&
            folders &&
            WorldKeys.world(WorldKeys.OVERWORLD) == overworld &&
            WorldKeys.parse("overworld").getOrNull() == WorldKeys.OVERWORLD &&
            WorldKeys.resolve("sculk-itest:nowhere") is SculkFailure.InvalidInput
        ok to "worlds $described, by key $byKey, by name $byName, by folder $folders"
    }

    private suspend fun storage() = verdict("storage-paths-match-the-servers-layout") {
        val modern = server.minecraftVersion.substringBefore('.').toInt() >= 26
        val expected = if (modern) WorldStorage.Layout.LEVEL_DIMENSIONS else WorldStorage.Layout.WORLD_FOLDERS
        val folders = server.worlds.associate { it.key.asString() to WorldStorage.dimensionDirectory(it) }
        val missing = folders.filterValues { !Files.isDirectory(it) }
        val level = WorldStorage.levelDirectory()
        val ok = WorldStorage.layout == expected && missing.isEmpty() && Files.isDirectory(level)
        ok to "layout ${WorldStorage.layout}, level $level, dimensions $folders, missing $missing, World.getWorldFolder ${overworld.worldFolder}"
    }

    private suspend fun tickets() {
        val area = ChunkArea(300, 300, 302, 302)
        val middle = ChunkPosition(301, 301)
        val corner = ChunkPosition(300, 300)
        verdict("chunk-tickets-hold-and-release") {
            val first = worlds.ticket(overworldKey, area).getOrThrow()
            val second = worlds.ticket(overworldKey, ChunkArea.of(middle)).getOrThrow()
            val held = ticketed(area.chunks())
            first.close()
            val afterFirst = ticketed(listOf(middle)) to ticketed(listOf(corner), expect = false)
            second.close()
            val afterBoth = ticketed(area.chunks(), expect = false)
            val tooMany = worlds.ticket(overworldKey, ChunkArea(0, 0, 40, 40))
            val ok = held && afterFirst.first && afterFirst.second && afterBoth && tooMany is SculkFailure.InvalidInput
            ok to "held $held, after the first closed $afterFirst, after both $afterBoth, 41x41 gave $tooMany"
        }
        verdict("chunk-tickets-close-with-their-scope") {
            val scope = sculk.scope.child("tickets")
            val ticket = worlds.ticket(overworldKey, area, scope.resources).getOrThrow()
            val held = ticketed(area.chunks())
            scope.close()
            val released = ticketed(area.chunks(), expect = false)
            (held && released && !ticket.isHeld) to "held $held, released with the scope $released"
        }
    }

    /** Whether every chunk is loaded and carries this plugin's ticket, or, with [expect] false, carries none. */
    private suspend fun ticketed(chunks: List<ChunkPosition>, expect: Boolean = true): Boolean {
        val world = overworld
        return regionBatch(chunks, { Location(world, it.x * 16.0, 64.0, it.z * 16.0) }) { chunk ->
            val has = plugin in world.getPluginChunkTickets(chunk.x, chunk.z)
            if (expect) has && world.isChunkLoaded(chunk.x, chunk.z) else !has
        }.all { it }
    }

    private suspend fun batches() {
        val gold = Material.GOLD_BLOCK.createBlockData()
        verdict("batches-edit-every-block-on-its-own-region") {
            val y = 100
            val box = BlockBox(-300, y, 40, 300, y, 42)
            val budget = 128
            // Folia has no server-wide tick number off a region thread, so the check counts global ticks itself.
            var ticks = 0
            val clock = sculk.scope.launch {
                while (true) {
                    delayTicks(1)
                    ticks++
                }
            }
            val batch = worlds.edit(overworldKey, BlockEdits.fill(box, gold), BatchOptions(blocksPerTick = budget)).getOrThrow()
            val parts = batch.progress.value.parts
            val done = batch.await().getOrThrow()
            clock.cancel()
            val samples = listOf(-300, -151, 0, 149, 300).flatMap { x -> listOf(x to 40, x to 42) }
            val world = overworld
            val read = regionBatch(samples, { (x, z) -> Location(world, x.toDouble(), y.toDouble(), z.toDouble()) }) { (x, z) ->
                world.getBlockAt(x, y, z).type
            }
            val chunks = ChunkArea.under(box).chunks()
            val expectedParts = if (kind.isRegionized) chunks.map { it.x shr sculk.regionShift }.distinct().size else 1
            val released = ticketed(chunks, expect = false)
            val ok = done.applied == box.volume &&
                read.all { it == Material.GOLD_BLOCK } &&
                parts == expectedParts &&
                ticks >= box.volume / (budget * parts) &&
                released
            ok to "parts $parts (expected $expectedParts), $done in $ticks ticks, samples $read, holds released $released"
        }
        verdict("closing-a-batch-stops-it") {
            val box = BlockBox(500, 100, 500, 563, 140, 563)
            val batch = worlds.edit(overworldKey, BlockEdits.fill(box, gold), BatchOptions(blocksPerTick = 64)).getOrThrow()
            withTimeout(60.seconds) { batch.progress.first { it.applied > 0 } }
            batch.close()
            val result = batch.await()
            val written = (result as? BatchCancelled)?.progress?.applied
            delayTicks(10)
            val world = overworld
            val last = withRegion(Location(world, 563.0, 140.0, 563.0)) { world.getBlockAt(563, 140, 563).type }
            val ok = written != null &&
                written in 1 until box.volume &&
                batch.progress.value.applied == written &&
                last == Material.AIR
            ok to "gave $result, progress after ten more ticks ${batch.progress.value}, last block $last"
        }
    }

    private suspend fun borders() = verdict("world-borders-change-on-the-global-region") {
        val world = overworld
        val spec = BorderSpec(12.5, -7.5, 640.0, warningDistance = 9)
        val set = withAsync { WorldBorders.set(world, spec) }.getOrThrow()
        val read = WorldBorders.get(world)
        val refused = withAsync { runCatching { WorldBorders.setNow(world, spec) }.exceptionOrNull() }
        val moving = WorldBorders.set(world, spec.copy(size = 320.0), 30.seconds).getOrThrow()
        delayTicks(20)
        val shrinking = WorldBorders.get(world).size
        val negative = WorldBorders.set(world, spec, (-1).seconds)
        val reset = WorldBorders.reset(world)
        val ok = set == spec &&
            read == spec &&
            refused is IllegalStateException &&
            moving.centerX == 12.5 &&
            shrinking < 640.0 &&
            shrinking > 320.0 &&
            negative is SculkFailure.InvalidInput &&
            reset.size == BorderSpec.MAX_SIZE
        ok to "set $set, read $read, off-thread $refused, shrinking to 320 read $shrinking after a second, reset $reset"
    }

    private suspend fun rays() = verdict("rays-hit-blocks-and-entities") {
        val world = overworld
        val origin = Location(world, 8.0, 120.0, 8.0)
        val stand = withRegion(origin) {
            // The server folder outlives a run, and a run that failed midway leaves its stands behind.
            world.getNearbyEntitiesByType(ArmorStand::class.java, origin, 32.0).forEach { it.remove() }
            world.getBlockAt(8, 120, 8).type = Material.STONE
            world.getBlockAt(8, 121, 8).type = Material.STONE
            world.spawn(Location(world, 20.5, 120.0, 8.5), ArmorStand::class.java) { it.setGravity(false) }
        }
        val looker = withRegion(origin) {
            world.spawn(Location(world, 8.5, 120.0, 2.5, 0f, 0f), ArmorStand::class.java) { it.setGravity(false) }
        }
        val south = Vector(0, 0, 1)
        val block = RayTraces.trace(Location(world, 8.5, 120.5, 0.5), south, 30.0, RayOptions(targets = RayTargets.BLOCKS)).getOrThrow()
        val entity = RayTraces.trace(Location(world, 20.5, 120.5, 0.5), south, 30.0, RayOptions(targets = RayTargets.ENTITIES)).getOrThrow()
        val either = RayTraces.trace(Location(world, 20.5, 120.5, 0.5), south, 30.0).getOrThrow()
        val miss = RayTraces.trace(Location(world, 8.5, 125.0, 8.5), Vector(0, 1, 0), 20.0).getOrThrow()
        val eyes = RayTraces.fromEyes(looker, 30.0).getOrThrow()
        val zero = RayTraces.trace(origin, Vector(0, 0, 0), 10.0)
        val tooFar = RayTraces.trace(origin, south, RayTraces.MAX_DISTANCE + 1)
        val offThread = withAsync { runCatching { RayTraces.traceNow(origin, south, 5.0) }.exceptionOrNull() }
        val long = RayTraces.trace(Location(world, 0.5, 120.5, 0.5), Vector(1, 0, 0), RayTraces.MAX_DISTANCE)
        withRegion(origin) {
            world.getBlockAt(8, 120, 8).type = Material.AIR
            world.getBlockAt(8, 121, 8).type = Material.AIR
            stand.remove()
            looker.remove()
        }
        val hitBlock = block as? RayResult.BlockHit
        val hitEntity = entity as? RayResult.EntityHit
        val longOk = long is SculkResult.Success || (kind.isRegionized && long is SculkFailure.UnsupportedCapability)
        val ok = hitBlock != null &&
            hitBlock.block.x == 8 &&
            hitBlock.block.z == 8 &&
            hitBlock.face == BlockFace.NORTH &&
            hitEntity?.entity?.uniqueId == stand.uniqueId &&
            (either as? RayResult.EntityHit)?.entity?.uniqueId == stand.uniqueId &&
            miss == RayResult.Miss &&
            (eyes as? RayResult.BlockHit)?.block?.z == 8 &&
            zero is SculkFailure.InvalidInput &&
            tooFar is SculkFailure.InvalidInput &&
            offThread is IllegalStateException &&
            longOk
        ok to "block $block, entity $entity, either $either, miss $miss, from eyes $eyes, zero $zero, " +
            "off-thread $offThread, ${RayTraces.MAX_DISTANCE}-block ray $long"
    }

    private suspend fun blocks() = verdict("blocks-parse-with-states-and-helpers") {
        val wheat = Blocks.parse("WHEAT[age=3]").getOrThrow()
        val log = Blocks.parse("Oak Log[axis=x]").getOrThrow()
        val stairs = Blocks.parse("oak_stairs").getOrThrow().withFacing(BlockFace.EAST).withWaterlogged(true)
        val typo = Blocks.parse("oak_logg") as? SculkFailure
        val badState = Blocks.parse("stone[age=3]") as? SculkFailure.InvalidInput
        val ok = wheat.ageOrNull == 3 && !wheat.isRipe && wheat.ripened().isRipe &&
            Blocks.write(log) == "minecraft:oak_log[axis=x]" &&
            stairs.facingOrNull == BlockFace.EAST && stairs.waterloggedOrNull == true &&
            typo?.hint?.contains("oak_log") == true && badState != null &&
            Blocks.parse(Blocks.write(stairs)).getOrNull() == stairs
        ok to "wheat $wheat, log ${Blocks.write(log)}, stairs $stairs, typo $typo, bad state $badState"
    }

    private suspend fun lifecycle() = verdict("worlds-are-created-and-unloaded-where-the-server-allows") {
        val spec = WorldSpec(WorldKey("sculk-itest:extra"), type = WorldType.FLAT, generateStructures = false)
        val created = worlds.create(spec)
        if (kind == PlatformInfo.Kind.FOLIA) {
            val other = server.worlds.drop(1).firstOrNull()?.let(WorldKeys::of)
            val unload = other?.let { worlds.unload(it) }
            val ok = created is SculkFailure.UnsupportedCapability && unload is SculkFailure.UnsupportedCapability
            return@verdict ok to "create gave $created, unloading $other gave $unload"
        }
        val key = created.getOrThrow()
        val world = WorldKeys.world(key) ?: return@verdict false to "created $key but no world is loaded under it"
        val again = worlds.create(spec).getOrNull()
        val folder = WorldStorage.dimensionDirectory(world)
        val edited = worlds.edit(key, BlockEdits.fill(BlockBox(0, 80, 0, 3, 80, 3), Material.STONE.createBlockData())).getOrThrow().await()
        val primary = worlds.unload(overworldKey)
        val unloaded = worlds.unload(key)
        val gone = WorldKeys.world(key) == null && key !in worlds.loaded()
        val ok = again == key &&
            Files.isDirectory(folder) &&
            edited is SculkResult.Success &&
            (primary as? WorldUnloadRefused)?.reason == WorldUnloadRefused.Reason.PRIMARY_WORLD &&
            unloaded is SculkResult.Success &&
            gone
        ok to "created ${world.name}=$key in $folder, edit $edited, unloading the primary world gave $primary, unloading it gave $unloaded"
    }

    private suspend fun withPlayer() {
        val bot = withAsync { BotDriver("SculkBot", server.port) }
        try {
            withAsync { bot.await("JOINED", 60) }
            val player = withTimeout(60.seconds) { joined.await() }
            delayTicks(40)
            playerBorders(bot, player)
            playerFiles(player)
            weather(player)
            GameplayChecks(sculk, server, worlds, verdict).run(bot, player)
        } finally {
            withAsync { bot.close() }
        }
    }

    private suspend fun playerBorders(bot: BotDriver, player: Player) = verdict("player-borders-reach-only-their-player") {
        val scope = sculk.scope.child("borders")
        withAsync { bot.skipPending() }
        val shown = WorldBorders.show(player, BorderSpec(100.5, -50.5, 64.0), scope.resources).getOrThrow()
        // Paper sends a player's border as its size, lerp and centre packets, and each later change as it happens.
        val size = withAsync { bot.await("BORDER", 20) { it.fields[0] == "SIZE" && it.fields[1].toDouble() == 64.0 } }
        val center = withAsync { bot.await("BORDER", 20) { it.fields[0] == "CENTER" && it.fields[1].toDouble() == 100.5 } }
        val seen = WorldBorders.of(player)
        val moved = shown.update(BorderSpec(100.5, -50.5, 32.0), 5.seconds).getOrThrow()
        val lerp = withAsync { bot.await("BORDER", 20) { it.fields[0] == "LERP" && it.fields[2].toDouble() == 32.0 } }
        val world = WorldBorders.get(player.world)
        scope.close()
        val restored = withAsync { bot.await("BORDER", 20) { it.fields[0] == "SIZE" && it.fields[1].toDouble() == world.size } }
        delayTicks(2)
        val after = WorldBorders.of(player)
        val ok = center.fields[2].toDouble() == -50.5 && seen?.size == 64.0 && moved.centerZ == -50.5 && !shown.isShown && after == null
        ok to "client saw $size, $center, $lerp, then $restored; Sculk read $seen, after closing $after"
    }

    private suspend fun view(player: Player): Triple<WeatherType?, Int, Int> = checkNotNull(
        withEntity(player) { Triple(player.playerWeather, player.viewDistance, player.simulationDistance) }.getOrNull(),
    ) { "the player left" }

    private suspend fun weather(player: Player) {
        verdict("weather-and-explosions-run-where-they-belong") {
            val world = overworld
            val thunder = withAsync { Weathers.set(world, WorldWeather.THUNDER, 10.minutes) }.getOrThrow()
            val refused = withAsync { runCatching { Weathers.setNow(world, WorldWeather.CLEAR) }.exceptionOrNull() }
            val clear = Weathers.set(world, WorldWeather.CLEAR).getOrThrow()
            val above = checkNotNull(withEntity(player) { player.location.clone().add(0.0, 40.0, 0.0) }.getOrNull()) { "the player left" }
            val exploded = withAsync { Explosions.explode(above, 1f, breakBlocks = false) }
            val ok = thunder == WorldWeather.THUNDER && clear == WorldWeather.CLEAR && refused is IllegalStateException && exploded
            ok to "thunder $thunder, clear $clear, off-thread $refused, exploded $exploded"
        }
        verdict("a-players-own-view-comes-back-when-its-scope-closes") {
            val scope = sculk.scope.child("views")
            val before = view(player)
            val sky = withAsync { PlayerViews.weather(player, WeatherType.DOWNFALL, scope.resources) }.getOrThrow()
            val distances = PlayerViews.distances(player, view = 5, simulation = 4, scope.resources).getOrThrow()
            delayTicks(5)
            val during = view(player)
            val refused = PlayerViews.distances(player, view = 40, simulation = null, scope.resources)
            val shown = sky.isShown && distances.isShown
            scope.close()
            delayTicks(5)
            val after = view(player)
            val ok = during == Triple(WeatherType.DOWNFALL, 5, 4) && shown && after == before && !sky.isShown &&
                refused is SculkFailure.InvalidInput
            ok to "before $before, during $during, after $after, out of range $refused"
        }
    }

    private suspend fun playerFiles(player: Player) = verdict("player-files-are-where-the-server-saves-them") {
        withEntity(player) { player.saveData() }.getOrNull()
        val files = WorldStorage.playerFiles(player.uniqueId)
        val saved = Files.isRegularFile(files.data)
        saved to "$files, data saved there $saved"
    }
}
