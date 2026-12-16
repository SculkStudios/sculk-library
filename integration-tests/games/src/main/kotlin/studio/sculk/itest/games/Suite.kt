@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.games

import org.bukkit.Bukkit
import org.bukkit.Difficulty
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.World
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.execution.withAsync
import studio.sculk.execution.withGlobal
import studio.sculk.game.Game
import studio.sculk.game.GamePool
import studio.sculk.game.GameSpec
import studio.sculk.game.GameVenues
import studio.sculk.game.Games
import studio.sculk.game.PoolSettings
import studio.sculk.game.paper.ArenaCopies
import studio.sculk.game.paper.ArenaSpec
import studio.sculk.game.paper.Arenas
import studio.sculk.game.paper.PaperGames
import studio.sculk.getOrThrow
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.SkipScenario
import studio.sculk.itest.harness.suspendingVerdict
import studio.sculk.paper.PaperRuntime
import studio.sculk.runtime.PlatformInfo
import studio.sculk.world.BlockBox
import studio.sculk.world.BlockEdits
import studio.sculk.world.WorldKeys
import studio.sculk.world.WorldSpec
import studio.sculk.world.WorldStorage
import studio.sculk.world.Worlds
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

internal const val NO_COPIES = "Folia cannot load or unload worlds while it runs, so Arenas.copies is refused there"

/** What every scenario shares: the games service, two real players and the template that arenas are copied from. */
internal class Suite(
    val sculk: PaperRuntime,
    val server: Server,
    val dataFolder: Path,
    val results: Scenarios,
) {
    val games: Games = PaperGames(sculk).games
    val worlds: Worlds = Worlds(sculk)
    val copiesSupported: Boolean = sculk.platform.kind != PlatformInfo.Kind.FOLIA
    val alpha = Guest("GameAlpha", server.port, sculk)
    val beta = Guest("GameBeta", server.port, sculk)
    val overworld: World get() = server.worlds.first()

    private var template: Path? = null
    private var templateFailure: String? = null

    /** The names of the copies a scenario's arena makes, such as `s1-arena-copy-3`, are told apart by its id. */
    val namespace: String = NamespacedKey(sculk.plugin, "arena").namespace

    suspend fun verdict(name: String, block: suspend () -> Pair<Boolean, String>) = results.suspendingVerdict(name, SCENARIO_LIMIT, block)

    /** The test servers run on peaceful, which heals and feeds players on its own: a state saved at 7 health would drift to 20. */
    suspend fun keepOwnHealth() = withGlobal { overworld.difficulty = Difficulty.EASY }

    /**
     * Builds a one-chunk stone platform in a world made for the purpose, saves and unloads it, and keeps its
     * folder as the template every copy is made from. Never fails: a scenario that needs it fails with the reason.
     */
    suspend fun prepareTemplate() {
        if (!copiesSupported) return
        try {
            val key = WorldKey(NamespacedKey(sculk.plugin, "template-source").asString())
            worlds.create(WorldSpec(key, generateStructures = false, generator = VoidWorld())).getOrThrow()
            val world = checkNotNull(WorldKeys.world(key)) { "the template world $key did not load" }
            val folder = WorldStorage.dimensionDirectory(world)
            val platform = BlockEdits.fill(BlockBox(0, PLATFORM_Y, 0, 15, PLATFORM_Y, 15), Material.STONE.createBlockData())
            worlds.edit(key, platform).getOrThrow().await().getOrThrow()
            worlds.unload(key, save = true).getOrThrow()
            val target = dataFolder.resolve("template")
            withAsync {
                deleteTree(target)
                copyTree(folder, target)
                check(Files.list(target.resolve("region")).use { files -> files.anyMatch { Files.size(it) > 0 } }) {
                    "the template $target holds no saved chunk"
                }
                deleteTree(folder)
            }
            template = target
        } catch (failure: Exception) {
            templateFailure = "${failure::class.simpleName}: ${failure.message}"
            sculk.log.error("The arena template could not be made.", failure)
        }
    }

    /** The template folder, or a skip where copies cannot be made and a failure where the template could not be built. */
    fun template(): Path {
        if (!copiesSupported) throw SkipScenario(NO_COPIES)
        return template ?: error("there is no arena template: $templateFailure")
    }

    /** The spec of an arena named [id]: on the template's platform where copies are made, on the flat main world elsewhere. */
    fun arenaSpec(id: String, copied: Boolean = copiesSupported): ArenaSpec =
        if (copied) platformSpec(id, 0.0, 0.0, PLATFORM_Y + 1.0) else platformSpec(id, FIXED_ORIGIN, FIXED_ORIGIN, FLAT_FLOOR)

    /** Arenas copied from the template where the server can, else one fixed arena in the main world. */
    fun venues(id: String, copied: Boolean = true, maxCopies: Int = 4): GameVenues =
        if (copied && copiesSupported) {
            Arenas.copies(sculk, arenaSpec(id, copied = true), template(), ArenaCopies(maxCopies = maxCopies))
        } else {
            Arenas.fixed(sculk, arenaSpec(id, copied = false), listOf(WorldKeys.of(overworld)))
        }

    /** The worlds loaded now that are copies of the arena [id]. */
    fun copiesOf(id: String): List<World> = Bukkit.getWorlds().filter { world ->
        world.key.namespace() == namespace && world.key.value().startsWith("$id-copy-")
    }

    /** Waits until every copy of arena [id] is unloaded; false when they are not within [seconds]. */
    suspend fun copiesGone(id: String, seconds: Long = 60): Boolean = try {
        until("the copies of $id to be unloaded", seconds) { copiesOf(id).isEmpty() }
        true
    } catch (waited: IllegalStateException) {
        false
    }

    /**
     * Opens a pool of one game at a time over arena [id], waits for its first game and runs [block] with it. The pool
     * is closed afterwards, which ends the game and gives its arena back.
     */
    suspend fun <S : Any, R> inGame(id: String, spec: GameSpec<S>, copied: Boolean = true, block: suspend (Game<S>, GamePool<S>) -> R): R {
        val pool = games.pool(spec, venues(id, copied), PoolSettings(maxGames = 1, idleGames = 1))
        try {
            val game = untilValue("a game of $id to open") { pool.games.firstOrNull() ?: pool.refusal() }
            return block(game, pool)
        } finally {
            runCatching { pool.close() }
            copiesGone(id)
        }
    }

    /** Both players as they are now, for the message of a wait that ran out. */
    suspend fun states(): String = buildString {
        for (guest in listOf(alpha, beta)) {
            if (isNotEmpty()) append("; ")
            append(guest.name).append(' ').append(runCatching { guest.look().toString() }.getOrElse { "is offline" })
        }
    }

    /** Fails at once when the pool could not prepare a venue, which no wait will mend; otherwise null. */
    private fun GamePool<*>.refusal(): Nothing? {
        lastFailure?.let { error("the pool could not open a game: ${it.message}") }
        return null
    }

    suspend fun connectGuests() {
        alpha.connect()
        beta.connect()
    }

    suspend fun disconnectGuests() {
        alpha.disconnectQuietly()
        beta.disconnectQuietly()
    }

    companion object {
        const val PLATFORM_Y = 64
        const val FIXED_ORIGIN = 300.0
        val SCENARIO_LIMIT = 150.seconds
    }
}
