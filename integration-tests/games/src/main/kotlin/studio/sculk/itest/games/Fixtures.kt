@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.games

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.future.await
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.generator.ChunkGenerator
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.delayTicks
import studio.sculk.execution.getOrNull
import studio.sculk.execution.withAsync
import studio.sculk.game.paper.ArenaPoint
import studio.sculk.game.paper.ArenaSpec
import studio.sculk.itest.bot.BotDriver
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.withEntity
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

/** The states of the games under test. */
internal sealed interface Phase {
    data object Lobby : Phase

    data object Playing : Phase

    data class Round(val n: Int) : Phase
}

/** Marks a folder as an arena copy; the sweep deletes marked folders and nothing else. */
internal const val ARENA_MARKER = ".sculk-arena-copy"

/** What a plugin's own `game_return` key holds, which the games write for a player owed a way back. */
internal fun returnKey(runtime: PaperRuntime): NamespacedKey = NamespacedKey(runtime.plugin, "game_return")

/** A world that generates nothing, with a fixed spawn, so a template holds only what a scenario builds in it. */
internal class VoidWorld : ChunkGenerator() {
    override fun getFixedSpawnLocation(world: World, random: Random): Location = Location(world, 0.5, 65.0, 0.5)
}

/**
 * The points of an arena in [floor]'s coordinates: a platform of one chunk at [originX], [originZ], with a spawn
 * for each team on opposite corners, a lobby in the middle and a spectator spawn above it.
 */
internal fun platformSpec(id: String, originX: Double, originZ: Double, floor: Double): ArenaSpec {
    fun point(x: Double, z: Double, yaw: Float = 0f, up: Double = 0.0) = ArenaPoint(originX + x, floor + up, originZ + z, yaw)
    val red = point(2.5, 12.5, yaw = 180f)
    val blue = point(12.5, 2.5, yaw = 90f)
    return ArenaSpec(
        id = id,
        spawns = listOf(red, blue),
        teamSpawns = mapOf("red" to listOf(red), "blue" to listOf(blue)),
        lobby = point(8.5, 8.5),
        spectatorSpawn = point(8.5, 8.5, up = 5.0),
    )
}

/** What a player's own state was or is, as read on their thread. */
internal data class Seen(
    val world: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val mode: GameMode,
    val health: Double,
    val food: Int,
    val level: Int,
    val items: Map<Int, String>,
    val owedReturn: String?,
) {
    fun near(world: String, x: Double, z: Double, y: Double? = null, horizontal: Double = 1.0): Boolean =
        this.world == world && hypot(this.x - x, this.z - z) <= horizontal && (y == null || abs(this.y - y) <= 2.0)

    fun near(other: Seen, horizontal: Double = 1.0): Boolean = near(other.world, other.x, other.z, other.y, horizontal)

    fun near(location: Location): Boolean = near(location.world?.key?.asString().orEmpty(), location.x, location.z, location.y)

    override fun toString(): String =
        "$mode in $world at ${"%.1f".format(x)}, ${"%.1f".format(y)}, ${"%.1f".format(z)}, health $health, food $food, level $level, " +
            "items $items, owed return $owedReturn"
}

/** [block] on [player]'s own thread; fails when they are gone. */
internal suspend fun <T> onPlayer(player: Player, block: suspend CoroutineScope.() -> T): T =
    checkNotNull(withEntity(player, block).getOrNull()) { "${player.name} is no longer online" }

/**
 * A real client joining as [name], who can quit and come back as the same player. The server's own
 * [player] object changes with each connection.
 */
internal class Guest(val name: String, private val port: Int, private val runtime: PaperRuntime) {
    private var bot: BotDriver? = null
    lateinit var player: Player
        private set

    val id: UUID get() = player.uniqueId

    /** Connects and waits until the server has the player in the world. */
    suspend fun connect() {
        val client = withAsync { BotDriver(name, port) }
        bot = client
        withAsync { client.await("JOINED", 60) }
        player = untilValue("$name to be online") { Bukkit.getPlayerExact(name) }
        until("$name to be in the world for a second") { onPlayer(player) { player.ticksLived >= 20 } }
    }

    /** Quits and waits until the server no longer has the player. */
    suspend fun disconnect() {
        val client = checkNotNull(bot) { "$name never connected" }
        bot = null
        withAsync { client.close() }
        until("$name to be offline") { Bukkit.getPlayerExact(name) == null }
    }

    /** Disconnects, ignoring a client that is gone already; for the end of a scenario. */
    suspend fun disconnectQuietly() {
        runCatching { if (bot != null) disconnect() }
    }

    suspend fun look(): Seen = onPlayer(player) {
        val at = player.location
        Seen(
            world = at.world?.key?.asString().orEmpty(),
            x = at.x,
            y = at.y,
            z = at.z,
            mode = player.gameMode,
            health = player.health,
            food = player.foodLevel,
            level = player.level,
            items = player.inventory.contents.withIndex().mapNotNull { (slot, stack) ->
                stack?.takeIf { !it.type.isAir }?.let { slot to "${it.type} x${it.amount}" }
            }.toMap(),
            owedReturn = player.persistentDataContainer.get(returnKey(runtime), PersistentDataType.STRING),
        )
    }

    /**
     * Gives the player a state of their own that differs from a game's in every part a game saves, and
     * moves them to [x], [z] of [world]. Returns what that looks like.
     */
    suspend fun prepare(world: World, x: Double, z: Double): Seen {
        val target = Location(world, x, FLAT_FLOOR, z, 45f, 10f)
        onPlayer(player) {
            player.inventory.clear()
            player.inventory.setItem(0, ItemStack(Material.DIAMOND, 5))
            player.inventory.setItem(8, ItemStack(Material.BREAD, 3))
            player.inventory.helmet = ItemStack(Material.IRON_HELMET)
            player.gameMode = GameMode.SURVIVAL
            player.health = OWN_HEALTH
            player.foodLevel = OWN_FOOD
            player.level = OWN_LEVEL
            player.teleportAsync(target).await()
        }
        until("$name to stand at their own spot") { look().near(world.key.asString(), x, z) }
        return look()
    }
}

/** Where players stand on the flat main world. */
internal const val FLAT_FLOOR = -60.0
internal const val OWN_HEALTH = 7.0
internal const val OWN_FOOD = 11
internal const val OWN_LEVEL = 3

/** What a game hands out; a player who left must never keep one. */
internal fun kit(): ItemStack = ItemStack(Material.NETHERITE_SWORD)

/**
 * Polls [poll] on the caller's thread, a few ticks apart, until it returns a value, and fails once [seconds] have
 * passed: every wait here has a deadline and none is a fixed pause.
 */
internal suspend fun <T : Any> untilValue(what: String, seconds: Long = 30, saw: suspend () -> String = { "" }, poll: suspend () -> T?): T {
    val deadline = System.nanoTime() + seconds * NANOS_PER_SECOND
    while (true) {
        poll()?.let { return it }
        if (System.nanoTime() >= deadline) error("$what did not happen within ${seconds}s${saw().let { if (it.isEmpty()) "" else "; $it" }}")
        delayTicks(2)
    }
}

internal suspend fun until(what: String, seconds: Long = 30, saw: suspend () -> String = { "" }, condition: suspend () -> Boolean) {
    untilValue(what, seconds, saw) { true.takeIf { condition() } }
}

private const val NANOS_PER_SECOND = 1_000_000_000L

/** What a scenario found: each failed expectation, and notes that say what was seen. */
internal class Findings {
    private val failed = mutableListOf<String>()
    private val notes = mutableListOf<String>()

    fun expect(ok: Boolean, what: String, saw: () -> String = { "" }) {
        if (ok) notes += what else failed += "$what was not so${saw().let { if (it.isEmpty()) "" else ": $it" }}"
    }

    fun note(text: String) {
        notes += text
    }

    fun verdict(): Pair<Boolean, String> =
        if (failed.isEmpty()) true to notes.joinToString("; ") else false to "${failed.joinToString("; ")} [seen: ${notes.joinToString("; ")}]"
}

internal fun deleteTree(folder: Path) {
    if (!Files.exists(folder)) return
    Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
}

internal fun copyTree(from: Path, to: Path) {
    Files.walk(from).use { paths ->
        paths.forEach { source ->
            val target = to.resolve(from.relativize(source).toString())
            if (Files.isDirectory(source)) Files.createDirectories(target) else Files.copy(source, target)
        }
    }
}
