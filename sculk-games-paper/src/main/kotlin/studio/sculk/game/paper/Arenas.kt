@file:OptIn(SculkInternal::class)

package studio.sculk.game.paper

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.generator.ChunkGenerator
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.WorldKey
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.execution.withGlobal
import studio.sculk.game.Game
import studio.sculk.game.GameParticipant
import studio.sculk.game.GameVenue
import studio.sculk.game.GameVenues
import studio.sculk.game.ParticipantRole
import studio.sculk.paper.PaperRuntime
import studio.sculk.runtime.PlatformInfo
import studio.sculk.world.BlockBox
import studio.sculk.world.WorldKeys
import studio.sculk.world.WorldSpec
import studio.sculk.world.WorldStorage
import studio.sculk.world.WorldUnloadRefused
import studio.sculk.world.Worlds
import java.io.IOException
import java.io.UncheckedIOException
import java.lang.management.ManagementFactory
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** A position and facing in an arena's world. */
@SculkExperimental
public data class ArenaPoint(
    public val x: Double,
    public val y: Double,
    public val z: Double,
    public val yaw: Float = 0f,
    public val pitch: Float = 0f,
)

/**
 * Where an arena puts people: [spawns] for players, or [teamSpawns] by team id in a game with teams,
 * [lobby] for players joining, [spectatorSpawn] for spectators and the eliminated, and the [bounds] of
 * the playing area, all in the arena world's block coordinates.
 */
@SculkExperimental
public data class ArenaSpec(
    /** Names the arena's copies, such as `skyfall-copy-3`: lower case letters, digits, `-`, `_` and `.`. */
    public val id: String,
    public val spawns: List<ArenaPoint>,
    public val teamSpawns: Map<String, List<ArenaPoint>> = emptyMap(),
    public val lobby: ArenaPoint? = null,
    public val spectatorSpawn: ArenaPoint? = null,
    public val bounds: BlockBox? = null,
) {
    init {
        require(id.matches(ID)) { "An arena id is lower case letters, digits, '-', '_' and '.', but was '$id'." }
        require(spawns.isNotEmpty()) { "An arena has at least one spawn." }
        require(teamSpawns.values.all { it.isNotEmpty() }) { "An arena's team has at least one spawn." }
    }

    private companion object {
        val ID = Regex("[a-z0-9._-]+")
    }
}

/**
 * An arena in a loaded world: the venue a game is played at. A game played at an arena sends joining
 * players to its [ArenaSpec.lobby] and spectators to its [ArenaSpec.spectatorSpawn] when it has them;
 * [sendToSpawns] places the players for the start of a round.
 */
@SculkExperimental
public class Arena internal constructor(
    override val name: String,
    public val spec: ArenaSpec,
    /** The world the arena is in. */
    public val world: WorldKey,
    private val teleport: (GameParticipant, Player, Location) -> Unit,
) : GameVenue {
    /**
     * Where [participant] of [game] spawns: on a team, the team's spawns in turn by the order its
     * players joined; otherwise the arena's spawns in turn by the order the game's players joined. Any thread.
     */
    public fun spawnFor(game: Game<*>, participant: GameParticipant): ArenaPoint {
        val team = participant.team
        val teamPoints = team?.let { spec.teamSpawns[it.id] }
        if (team != null && teamPoints != null) return teamPoints[team.players.indexOf(participant).coerceAtLeast(0) % teamPoints.size]
        return spec.spawns[game.players.indexOf(participant).coerceAtLeast(0) % spec.spawns.size]
    }

    /** [point] in the arena's world, or null when the world is not loaded. Any thread. */
    public fun location(point: ArenaPoint): Location? =
        WorldKeys.world(world)?.let { Location(it, point.x, point.y, point.z, point.yaw, point.pitch) }

    /** Whether [location] is in the arena's world and within its bounds; any position of the world without bounds. Any thread. */
    public fun contains(location: Location): Boolean {
        val inWorld = location.world?.let(WorldKeys::of) == world
        val box = spec.bounds ?: return inWorld
        return inWorld &&
            location.blockX in box.minX..box.maxX && location.blockY in box.minY..box.maxY && location.blockZ in box.minZ..box.maxZ
    }

    /**
     * Teleports every connected player of [game] to [spawnFor] and every spectator to the spectator
     * spawn, when the arena has one. Each teleport runs on that player's thread, unless they left the game
     * by then; returns at once.
     */
    public fun sendToSpawns(game: Game<*>) {
        game.participants.filter { it.isConnected }.forEach { participant ->
            val point = if (participant.isPlaying) spawnFor(game, participant) else spec.spectatorSpawn
            val player = Bukkit.getPlayer(participant.id) ?: return@forEach
            val target = point?.let(::location) ?: return@forEach
            teleport(participant, player, target)
        }
    }

    internal fun arrival(participant: GameParticipant): Location? =
        (if (participant.role == ParticipantRole.PLAYER) spec.lobby else spec.spectatorSpawn)?.let(::location)

    override fun toString(): String = "Arena($name in $world)"
}

/** The arena [this] game is played at, or null when its venue is none or not an arena. */
@SculkExperimental
public val Game<*>.arena: Arena? get() = venue as? Arena

/**
 * How [Arenas.copies] copies a template world: at most [maxCopies] at once, each created as
 * [environment] with no terrain generated beyond what the template holds.
 */
@SculkExperimental
public data class ArenaCopies(
    public val maxCopies: Int = 4,
    public val environment: World.Environment = World.Environment.NORMAL,
    /** How long to wait between attempts to unload a copy whose players are still being moved out. */
    public val unloadRetryTicks: Int = 20,
    public val unloadAttempts: Int = 30,
) {
    init {
        require(maxCopies >= 1) { "At least one copy, but was $maxCopies." }
        require(unloadRetryTicks >= 1 && unloadAttempts >= 1) { "Unloading is tried at least once, at least a tick apart." }
    }
}

/** Arenas to run a [studio.sculk.game.GamePool]'s games at. */
@SculkExperimental
public object Arenas {
    /**
     * One arena of [spec] in each of [worlds], which are loaded and stay so; a game gets a free one and
     * gives it back on ending. The pool runs at most as many games as there are worlds.
     */
    public fun fixed(runtime: PaperRuntime, spec: ArenaSpec, worlds: List<WorldKey>): GameVenues {
        require(worlds.isNotEmpty()) { "Fixed arenas need at least one world." }
        require(worlds.toSet().size == worlds.size) { "Each world holds one arena of a spec, but $worlds repeats one." }
        return FixedArenas(worlds.mapIndexed { index, world -> Arena("${spec.id}-${index + 1}", spec, world, teleporter(runtime)) })
    }

    /**
     * A fresh copy of the world folder [template] for every game, named `<id>-copy-<n>`: copied off the
     * tick threads, loaded through [Worlds.create] on the global region, and unloaded without saving
     * and deleted once its game ends. Copies a crash left behind are deleted before the first copy; a
     * copy made since this server started, or holding a loaded world or a template of this plugin, is never
     * one of them.
     *
     * On 1.21.11 and before [template] is a world folder, `level.dat` and `region` included; on 26.1
     * and later, where one level holds every dimension, it is a dimension folder holding `region`,
     * `entities` and `poi`, and the copy is a dimension of the server's level. Acquiring fails with
     * [SculkFailure.UnsupportedCapability] on Folia, which cannot load or unload worlds while running:
     * use [fixed] there.
     */
    public fun copies(runtime: PaperRuntime, spec: ArenaSpec, template: Path, settings: ArenaCopies = ArenaCopies()): GameVenues =
        CopiedArenas(runtime, spec, template, settings)
}

private class FixedArenas(private val arenas: List<Arena>) : GameVenues {
    private val taken = ConcurrentHashMap.newKeySet<Arena>()

    override val capacity: Int get() = arenas.size

    override suspend fun acquire(): SculkResult<GameVenue> {
        val free = arenas.firstOrNull { taken.add(it) }
            ?: return SculkFailure.OperationFailed("acquire an arena", IllegalStateException("all ${arenas.size} arenas are in use"))
        return SculkResult.success(free)
    }

    override suspend fun release(venue: GameVenue) {
        taken.remove(venue)
    }
}

private class CopiedArenas(
    private val runtime: PaperRuntime,
    private val spec: ArenaSpec,
    private val template: Path,
    private val settings: ArenaCopies,
) : GameVenues {
    private val worlds = Worlds(runtime)
    private val counter = AtomicInteger()
    private val swept = AtomicBoolean()
    private val namespace = NamespacedKey(runtime.plugin, "arena").namespace

    init {
        templates.add(template)
    }

    override val capacity: Int get() = settings.maxCopies

    override suspend fun acquire(): SculkResult<GameVenue> {
        if (runtime.platform.kind == PlatformInfo.Kind.FOLIA) {
            return SculkFailure.UnsupportedCapability(
                "Arenas copied from a template",
                "Folia cannot load or unload worlds while it runs",
                "Use Arenas.fixed with worlds the server loads at startup.",
            )
        }
        val copy = try {
            if (swept.compareAndSet(false, true)) {
                val loaded = withGlobal { loadedFolders() }
                withAsync { sweep(loaded) }
            }
            withAsync { copyToFreeFolder() }
        } catch (failed: IOException) {
            return SculkFailure.OperationFailed("copy the arena template $template", failed)
        }
        val worldSpec = WorldSpec(copy.key, copy.name, settings.environment, generateStructures = false, generator = VoidGenerator())
        val created = worlds.create(worldSpec)
        return when (created) {
            is SculkResult.Success -> SculkResult.success(Arena(copy.name, spec, created.value, teleporter(runtime)))

            is SculkFailure -> {
                withAsync { ArenaFiles.delete(copy.folder) }
                created
            }
        }
    }

    override suspend fun release(venue: GameVenue) {
        val arena = venue as? Arena ?: return
        var attempt = 0
        while (true) {
            val unloaded = worlds.unload(arena.world, save = false)
            if (unloaded is SculkResult.Success) break
            val busy = (unloaded as? WorldUnloadRefused)?.reason == WorldUnloadRefused.Reason.PLAYERS_PRESENT
            if (!busy || ++attempt >= settings.unloadAttempts) {
                runtime.log.warn("Arena copy ${arena.name} stays loaded: ${(unloaded as SculkFailure).message}")
                return
            }
            delayTicks(settings.unloadRetryTicks)
        }
        try {
            withAsync { ArenaFiles.delete(folderOf(arena.world, arena.name)) }
        } catch (failed: IOException) {
            runtime.log.warn("Arena copy ${arena.name} was unloaded, but its folder could not be deleted.", failed)
        }
    }

    private class Copy(val name: String, val key: WorldKey, val folder: Path)

    private fun copyToFreeFolder(): Copy {
        repeat(MAX_NAME_TRIES) {
            val name = "${spec.id}-copy-${counter.incrementAndGet()}"
            val key = WorldKey(NamespacedKey(runtime.plugin, name).asString())
            val folder = folderOf(key, name)
            // A taken folder is one that could not be swept, such as one another server process holds; try the next name.
            if (WorldKeys.world(key) == null && ArenaFiles.copyTemplate(template, folder)) return Copy(name, key, folder)
        }
        throw IOException("no free folder for a copy of ${spec.id} after $MAX_NAME_TRIES names")
    }

    private fun copiesFolder(): Path = when (WorldStorage.layout) {
        WorldStorage.Layout.WORLD_FOLDERS -> Bukkit.getWorldContainer().toPath()
        WorldStorage.Layout.LEVEL_DIMENSIONS -> WorldStorage.levelDirectory().resolve("dimensions").resolve(namespace)
    }

    private fun folderOf(key: WorldKey, name: String): Path = when (WorldStorage.layout) {
        WorldStorage.Layout.WORLD_FOLDERS -> copiesFolder().resolve(name)
        WorldStorage.Layout.LEVEL_DIMENSIONS -> copiesFolder().resolve(key.value.substringAfter(':'))
    }

    private fun sweep(loaded: List<Path?>) {
        val started = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().startTime)
        ArenaFiles.sweep(copiesFolder(), loaded, started, templates.toList()) { folder, failure ->
            runtime.log.warn("$folder may hold arena copies an earlier run left behind, but could not be cleaned up and is kept.", failure)
        }
    }

    // A world can keep its files in its own folder, its dimension's or both; null stands for one that names neither.
    private fun loadedFolders(): List<Path?> = Bukkit.getWorlds().flatMap { world ->
        try {
            listOf(WorldStorage.dimensionDirectory(world), world.worldFolder.toPath())
        } catch (unknown: RuntimeException) {
            listOf(null)
        }
    }

    private companion object {
        const val MAX_NAME_TRIES = 100

        // Of every provider, as each one's sweep goes through the copies of all of them.
        val templates: MutableSet<Path> = ConcurrentHashMap.newKeySet()
    }
}

// Teleports a participant on their own thread, as Folia requires of teleportAsync.
private fun teleporter(runtime: PaperRuntime): (GameParticipant, Player, Location) -> Unit =
    { participant, player, target -> runtime.changeParticipant(participant, player) { player.teleportAsync(target) } }

// Generates nothing: a copy holds only the template's chunks, and anything past them stays void.
private class VoidGenerator : ChunkGenerator()

/** The files of arena copies. Blocking: runs off the tick threads. */
internal object ArenaFiles {
    /** Marks a folder as an arena copy, so a sweep deletes copies and nothing else. */
    const val MARKER = ".sculk-arena-copy"

    // A copied uid.dat would give the copy the template's world id, which the server refuses to load twice.
    // A template that was a copy itself has the marker, whose age tells when this copy was made.
    private val SKIPPED = setOf("uid.dat", "session.lock", MARKER)

    /**
     * Copies [template] into [destination] and then marks it as a copy; false, changing nothing, when [destination]
     * exists already. A copy that fails is deleted again before the failure is thrown.
     */
    fun copyTemplate(
        template: Path,
        destination: Path,
        copy: (Path, Path) -> Unit = { source, target -> Files.copy(source, target) },
    ): Boolean {
        if (!template.isDirectory()) throw IOException("The arena template $template is not a folder.")
        Files.createDirectories(destination.parent)
        try {
            Files.createDirectory(destination)
        } catch (taken: FileAlreadyExistsException) {
            return false
        }
        try {
            fill(template, destination, copy)
        } catch (failure: Throwable) {
            try {
                delete(destination)
            } catch (kept: IOException) {
                failure.addSuppressed(kept)
            }
            throw if (failure is UncheckedIOException) failure.cause ?: failure else failure
        }
        return true
    }

    private fun fill(template: Path, destination: Path, copy: (Path, Path) -> Unit) {
        Files.walk(template).use { paths ->
            paths.forEach { source ->
                val relative = template.relativize(source)
                if (relative.toString().isEmpty() || relative.getName(0).name in SKIPPED) return@forEach
                val target = destination.resolve(relative.toString())
                if (source.isDirectory()) Files.createDirectories(target) else copy(source, target)
            }
        }
        Files.createFile(destination.resolve(MARKER))
    }

    /** Deletes [folder] and everything in it; nothing happens when it does not exist. */
    fun delete(folder: Path) {
        if (!folder.exists()) return
        try {
            Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        } catch (unreadable: UncheckedIOException) {
            throw unreadable.cause ?: IOException(unreadable)
        }
    }

    /**
     * Deletes every copy in [parent] marked before [started], when this server did, unless one of the
     * [loaded] world folders or [templates] is it or lies in it. Keeps every copy while a loaded world's
     * folder is unknown (null) or one of those cannot be resolved, and any copy that cannot be read or
     * deleted; [onKept] hears why.
     */
    fun sweep(
        parent: Path,
        loaded: List<Path?>,
        started: Instant,
        templates: List<Path> = emptyList(),
        delete: (Path) -> Unit = ::delete,
        onKept: (Path, IOException) -> Unit,
    ) {
        if (!parent.isDirectory()) return
        val copies: List<Path>
        val inUse: List<Path>
        val sweeping: String
        try {
            copies = parent.listDirectoryEntries().filter { it.isDirectory(LinkOption.NOFOLLOW_LINKS) && it.resolve(MARKER).exists() }
            inUse = loaded.map { resolved(it ?: throw IOException("a loaded world does not say where its files are")) } +
                templates.map(::resolved)
            // Interned, so one object for every plugin's own copy of this class: they share the folder as well.
            sweeping = "sculk-arena-sweep ${resolved(parent)}".intern()
        } catch (unknown: IOException) {
            return onKept(parent, unknown)
        }
        copies.forEach { copy ->
            try {
                // Held from reading the marker until the copy is gone: a second sweep deciding meanwhile could delete what
                // was made under the freed name since. Making one needs no lock, as the name is free only then.
                synchronized(sweeping) { if (isLeftover(copy, inUse, started)) delete(copy) }
            } catch (failure: IOException) {
                onKept(copy, failure)
            }
        }
    }

    private fun isLeftover(copy: Path, inUse: List<Path>, started: Instant): Boolean {
        val marker = copy.resolve(MARKER)
        if (!marker.exists()) return false
        val folder = copy.toRealPath()
        return marker.getLastModifiedTime().toInstant() < started && inUse.none { it.startsWith(folder) }
    }

    // Links resolved as far as the path exists, so one folder named two ways compares equal.
    private fun resolved(path: Path): Path {
        val absolute = path.toAbsolutePath().normalize()
        val existing = generateSequence(absolute) { it.parent }.firstOrNull { it.exists() } ?: return absolute
        return existing.toRealPath().resolve(existing.relativize(absolute)).normalize()
    }
}
