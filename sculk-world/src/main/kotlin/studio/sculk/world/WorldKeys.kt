package studio.sculk.world

import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import org.bukkit.Server
import org.bukkit.World
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.nio.file.Path
import java.util.UUID

/**
 * Worlds by namespaced key, and the names configuration written for older servers used. Keys stay
 * the same across every supported version (`minecraft:overworld`, `minecraft:the_nether`,
 * `minecraft:the_end`, and the key a plugin gave its own world); Bukkit names are what a server
 * owner sees and may differ. Store keys, resolve whatever a person typed. Every member runs on any thread.
 */
@SculkExperimental
public object WorldKeys {
    /** The overworld's key. */
    public val OVERWORLD: WorldKey = WorldKey("minecraft:overworld")

    /** The Nether's key. */
    public val THE_NETHER: WorldKey = WorldKey("minecraft:the_nether")

    /** The End's key. */
    public val THE_END: WorldKey = WorldKey("minecraft:the_end")

    /** [world]'s key. */
    public fun of(world: World): WorldKey = WorldKey(world.key.asString())

    /** The loaded world under [key], or null when none is. */
    public fun world(key: WorldKey): World? = Bukkit.getWorld(Key.key(key.value))

    /**
     * [text] as a key, `minecraft:` when it has no namespace, or [SculkFailure.InvalidInput] when it
     * is not a valid key. Says nothing about whether such a world is loaded.
     */
    public fun parse(text: String): SculkResult<WorldKey> {
        val key =
            keyOrNull(text.trim()) ?: return SculkFailure.InvalidInput("world key", "a namespaced key like minecraft:overworld", "'$text'")
        return SculkResult.success(WorldKey(key.asString()))
    }

    /**
     * The loaded world [text] names, tried in this order: a namespaced key; a Bukkit world name, as
     * older configuration stores; a key in the `minecraft` namespace; and the default worlds'
     * folder names (`world`, `world_nether`, `world_the_end` for a level named `world`), which name
     * the overworld, the Nether and the End whatever the server now calls them. Otherwise
     * [SculkFailure.InvalidInput] listing the loaded worlds.
     */
    public fun resolve(text: String): SculkResult<World> {
        val trimmed = text.trim()
        val worlds = Bukkit.getWorlds()
        val found = (if (':' in trimmed) keyOrNull(trimmed)?.let { Bukkit.getWorld(it) } else null)
            ?: Bukkit.getWorld(trimmed)
            ?: keyOrNull(trimmed.lowercase())?.let { Bukkit.getWorld(it) }
            ?: worlds.firstOrNull()?.let { primary -> defaultFolder(primary.name, trimmed)?.let(::world) }
        return found?.let { SculkResult.success(it) } ?: SculkFailure.InvalidInput(
            "world",
            "a loaded world's key or name: ${worlds.joinToString { "${it.key.asString()} (${it.name})" }}",
            "'$text'",
        )
    }

    /** Which default world [name] meant in a level called [level], by the folder names worlds had up to 1.21.11. */
    internal fun defaultFolder(level: String, name: String): WorldKey? = when (name) {
        level -> OVERWORLD
        "${level}_nether" -> THE_NETHER
        "${level}_the_end" -> THE_END
        else -> null
    }
}

/**
 * Where the server keeps a world's files. Up to 1.21.11 every Bukkit world was a folder of the
 * world container, the Nether's chunks under `world_nether/DIM-1` and the End's under
 * `world_the_end/DIM1`, with players under the primary world's `playerdata`, `advancements` and
 * `stats`. From 26.1 the level is one folder: each dimension under `dimensions/<namespace>/<key>`
 * and players under `players/data`, `players/advancements` and `players/stats`. Paper converts
 * older levels when it starts. The paths are computed; nothing is created or read. Any thread.
 */
@SculkExperimental
public object WorldStorage {
    /** How the running server lays out its level. */
    @SculkExperimental
    public enum class Layout {
        /** 1.21.11 and before: one folder per world. */
        WORLD_FOLDERS,

        /** 26.1 and later: one level folder holding every dimension. */
        LEVEL_DIMENSIONS,
    }

    // Server.getLevelDirectory arrived with the 26.1 layout and is absent from the floor API this
    // module compiles against, so it is found once by handle; its presence decides, not the version.
    private val levelDirectoryHandle: MethodHandle? by lazy {
        try {
            MethodHandles.publicLookup().findVirtual(Server::class.java, "getLevelDirectory", MethodType.methodType(Path::class.java))
        } catch (missing: NoSuchMethodException) {
            null
        }
    }

    /** How the running server lays out its level. */
    public val layout: Layout get() = if (levelDirectoryHandle != null) Layout.LEVEL_DIMENSIONS else Layout.WORLD_FOLDERS

    /** The level folder: the primary world's folder, `world` unless `level-name` says otherwise. */
    public fun levelDirectory(): Path = when (layout) {
        Layout.LEVEL_DIMENSIONS -> levelDirectoryHandle?.invoke(Bukkit.getServer()) as Path
        Layout.WORLD_FOLDERS -> Bukkit.getWorldContainer().toPath().resolve(primaryName())
    }

    /** The folder holding [world]'s `region`, `entities`, `poi` and `data` folders. */
    public fun dimensionDirectory(world: World): Path = when (layout) {
        Layout.LEVEL_DIMENSIONS -> levelDirectory().resolve("dimensions").resolve(world.key.namespace()).resolve(world.key.value())

        Layout.WORLD_FOLDERS -> world.worldFolder.toPath().let { folder ->
            when (world.environment) {
                World.Environment.NETHER -> folder.resolve("DIM-1")
                World.Environment.THE_END -> folder.resolve("DIM1")
                else -> folder
            }
        }
    }

    /** The folder of [world]'s region files. */
    public fun regionDirectory(world: World): Path = dimensionDirectory(world).resolve("region")

    /** Where the server saves the player with [id]: their data, advancements and statistics. */
    public fun playerFiles(id: UUID): PlayerFiles {
        val level = levelDirectory()
        return when (layout) {
            Layout.LEVEL_DIMENSIONS -> level.resolve("players").let { players ->
                PlayerFiles(
                    players.resolve("data/$id.dat"),
                    players.resolve("advancements/$id.json"),
                    players.resolve("stats/$id.json"),
                )
            }

            Layout.WORLD_FOLDERS -> PlayerFiles(
                level.resolve("playerdata/$id.dat"),
                level.resolve("advancements/$id.json"),
                level.resolve("stats/$id.json"),
            )
        }
    }

    private fun primaryName(): String = Bukkit.getWorlds().firstOrNull()?.name ?: "world"
}

/** A player's saved files; each may not exist yet. */
@SculkExperimental
public data class PlayerFiles(public val data: Path, public val advancements: Path, public val stats: Path)
