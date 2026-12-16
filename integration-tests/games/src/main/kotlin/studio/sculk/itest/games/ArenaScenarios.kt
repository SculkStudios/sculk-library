@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.games

import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.execution.withAsync
import studio.sculk.game.gameSpec
import studio.sculk.game.paper.ArenaCopies
import studio.sculk.game.paper.Arenas
import studio.sculk.game.paper.arena
import studio.sculk.game.paper.join
import studio.sculk.getOrThrow
import studio.sculk.paper.withRegion
import studio.sculk.world.WorldKeys
import studio.sculk.world.WorldSpec
import studio.sculk.world.WorldStorage
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant

internal const val COPIED_ARENA = "a-copied-arena-loads-seats-teams-at-their-spawns-and-vanishes-when-the-game-ends"
internal const val SWEEP = "a-leftover-copy-is-swept-while-the-template-and-a-loaded-world-survive"

/** Two teams who are sent to their own spawns when the game starts. */
internal fun Suite.teamGame() = gameSpec<Phase>("team-fight", Phase.Lobby) {
    players(min = 2, max = 2)
    teams {
        team("red", "<red>Red", NamedTextColor.RED)
        team("blue", "<blue>Blue", NamedTextColor.BLUE)
    }
    state(Phase.Playing) {
        onEnter { game.arena?.sendToSpawns(game) }
    }
}

internal suspend fun Suite.copiedArena() = verdict(COPIED_ARENA) {
    template()
    val found = Findings()
    val id = "s1-arena"
    val spec = arenaSpec(id)
    val homeAlpha = alpha.prepare(overworld, 60.5, 60.5)
    val homeBeta = beta.prepare(overworld, -60.5, 60.5)
    inGame(id, teamGame()) { game, _ ->
        val arena = checkNotNull(game.arena) { "the game has no arena: ${game.venue}" }
        val world = checkNotNull(WorldKeys.world(arena.world)) { "the arena's world ${arena.world} is not loaded" }
        val folder = WorldStorage.dimensionDirectory(world)
        val key = arena.world
        found.expect(Files.exists(folder.resolve(ARENA_MARKER)), "the copy's folder is marked as a copy") { "$folder" }
        val platform = withRegion(Location(world, 5.0, 64.0, 5.0)) { world.getBlockAt(5, 64, 5).type }
        found.expect(platform == Material.STONE, "the copy holds the template's platform") { "block at 5 64 5 is $platform" }

        game.join(alpha.player).getOrThrow()
        game.join(beta.player).getOrThrow()
        val lobby = checkNotNull(arena.location(checkNotNull(spec.lobby))) { "the lobby has no world" }
        until("both players to arrive at the lobby", saw = this::states) { alpha.look().near(lobby) && beta.look().near(lobby) }
        found.expect(game.participant(alpha.id)?.team?.id == "red", "the first player is on red") { "${game.participant(alpha.id)?.team}" }
        found.expect(game.participant(beta.id)?.team?.id == "blue", "the second player is on blue") { "${game.participant(beta.id)?.team}" }

        game.transition(Phase.Playing)
        val red = checkNotNull(arena.location(checkNotNull(spec.teamSpawns["red"]).first())) { "no red spawn" }
        val blue = checkNotNull(arena.location(checkNotNull(spec.teamSpawns["blue"]).first())) { "no blue spawn" }
        until("each player to arrive at their team's spawn", saw = this::states) { alpha.look().near(red) && beta.look().near(blue) }
        found.note("red stands at ${alpha.look().x}, ${alpha.look().z}, blue at ${beta.look().x}, ${beta.look().z}")

        game.end()
        until("the arena's world to be unloaded and its folder deleted", 60, this::states) { WorldKeys.world(key) == null && !Files.exists(folder) }
        found.note("world $key unloaded and $folder deleted")
        until("both players to be back where they were", 30, this::states) { alpha.look().near(homeAlpha) && beta.look().near(homeBeta) }
        found.note("players are back at their own spots")
    }
    found.verdict()
}

/**
 * Leftovers as the sweep recognises them: a folder with the copy marker, written before this server started, that no
 * loaded world and no template is or lies in. A copy made since the start, a template and a loaded world are
 * marked the same way, and each must still be there afterwards.
 */
internal suspend fun Suite.sweptLeftovers() = verdict(SWEEP) {
    val template = template()
    val found = Findings()
    val parent = copiesFolder()
    val started = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().startTime)
    val old = FileTime.from(started.minus(Duration.ofHours(1)))
    val leftover = parent.resolve("s6-arena-copy-901")
    val fresh = parent.resolve("s6-arena-copy-902")
    val mine = parent.resolve("s6-template")
    val loadedKey = WorldKey(NamespacedKey(sculk.plugin, "s6-loaded").asString())
    var loadedFolder: Path? = null
    try {
        withAsync {
            Files.createDirectories(parent)
            listOf(leftover to old, fresh to FileTime.from(Instant.now()), mine to old).forEach { (folder, written) ->
                deleteTree(folder)
                copyTree(template, folder)
                mark(folder, written)
            }
        }
        worlds.create(WorldSpec(loadedKey, generateStructures = false, generator = VoidWorld())).getOrThrow()
        val loaded = checkNotNull(WorldKeys.world(loadedKey)) { "the world $loadedKey did not load" }
        val loadedFolder = WorldStorage.dimensionDirectory(loaded).also { loadedFolder = it }
        check(loadedFolder.toAbsolutePath().normalize().startsWith(parent.toAbsolutePath().normalize())) {
            "the loaded world keeps its files in $loadedFolder, outside the folder $parent that copies are made in"
        }
        withAsync {
            Files.createDirectories(loadedFolder)
            mark(loadedFolder, old)
        }
        found.expect(
            listOf(leftover, fresh, mine, loadedFolder).all { Files.exists(it.resolve(ARENA_MARKER)) },
            "the leftover, a fresh copy, the template and the loaded world's folder are all marked before the sweep",
        )

        val venues = Arenas.copies(sculk, arenaSpec("s6-arena", copied = true), mine, ArenaCopies(maxCopies = 1))
        val venue = venues.acquire().getOrThrow()
        found.expect(!Files.exists(leftover), "the leftover from an earlier run was deleted") { "$leftover is still there" }
        found.expect(Files.exists(fresh), "a copy made since the server started was kept") { "$fresh is gone" }
        found.expect(Files.isDirectory(mine.resolve("region")), "the template in the copies' folder was kept") { "$mine lost its region folder" }
        found.expect(Files.exists(loadedFolder.resolve(ARENA_MARKER)), "the loaded world's folder was kept") { "$loadedFolder lost its marker" }
        found.expect(WorldKeys.world(loadedKey) != null, "the loaded world is still loaded")
        found.expect(copiesOf("s6-arena").size == 1, "the new copy is loaded") { "copies loaded: ${copiesOf("s6-arena").map { it.name }}" }
        venues.release(venue)
        found.expect(copiesGone("s6-arena"), "the new copy is unloaded again")
    } finally {
        runCatching { worlds.unload(loadedKey, save = false) }
        withAsync { listOf(leftover, fresh, mine).forEach { runCatching { deleteTree(it) } } }
        loadedFolder?.let { folder -> runCatching { withAsync { deleteTree(folder) } } }
    }
    found.verdict()
}

private fun mark(folder: Path, written: FileTime) {
    val marker = folder.resolve(ARENA_MARKER)
    if (!Files.exists(marker)) Files.createFile(marker)
    Files.setLastModifiedTime(marker, written)
}

/** Where copies are made: the world container, or this plugin's namespace in the level's dimensions. */
internal fun Suite.copiesFolder(): Path = when (WorldStorage.layout) {
    WorldStorage.Layout.WORLD_FOLDERS -> org.bukkit.Bukkit.getWorldContainer().toPath()
    WorldStorage.Layout.LEVEL_DIMENSIONS -> WorldStorage.levelDirectory().resolve("dimensions").resolve(namespace)
}
