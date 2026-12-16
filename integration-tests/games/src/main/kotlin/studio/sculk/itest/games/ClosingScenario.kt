@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.games

import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin
import studio.sculk.annotation.SculkExperimental
import studio.sculk.game.Games
import studio.sculk.game.PoolSettings
import studio.sculk.game.QueueTicket
import studio.sculk.game.gameSpec
import studio.sculk.game.paper.enqueue
import studio.sculk.game.paper.join
import studio.sculk.getOrThrow
import studio.sculk.itest.harness.Scenarios
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal const val CLOSING = "nothing-is-left-after-the-scope-closes"

private val CLOSE_DEADLINE_NANOS = TimeUnit.SECONDS.toNanos(60)
private const val POLL_MILLIS = 250L
private const val COPY_WAIT_SECONDS = 20L

/**
 * Leaves a game with a player in it, a player waiting in its pool's queue and, where copies are made, a loaded arena, then
 * disables the plugin, which closes the scope everything belongs to. Nothing of the plugin can run afterwards, so a thread
 * of its own looks at what is left, records the verdict, writes the results and stops the server. A copied arena does stay
 * loaded, as `GamePool` says, and the next start's sweep deletes it. True once that thread owns the end of the run.
 */
internal suspend fun Suite.closeWithTheScope(resultsFile: File): Boolean {
    val id = "s8-arena"
    val plugin = sculk.plugin
    val service = games
    val spec = gameSpec<Phase>("closing-duel", Phase.Lobby) {
        players(min = 1, max = 1)
        state(Phase.Playing) {}
    }
    val playing = alpha.id
    val waiting = beta.id
    var before = ""
    try {
        val pool = service.pool(spec, venues("s8-fixed", copied = false), PoolSettings(maxGames = 1, idleGames = 1))
        val game = untilValue("a game to open") { pool.games.firstOrNull() }
        game.join(alpha.player).getOrThrow()
        until("alpha to be in the game", saw = this::states) { service.gameOf(playing) === game }
        val ticket = pool.enqueue(beta.player).getOrThrow()
        check(ticket is QueueTicket.Waiting) { "beta was not left waiting: $ticket" }
        // Copies are scenario 1's to prove: where they cannot be made, this one still closes the pools it can open.
        val copied = if (copiesSupported) {
            service.pool(spec, venues(id, copied = true, maxCopies = 1), PoolSettings(maxGames = 1, idleGames = 1))
        } else {
            null
        }
        val copy = copied?.let { opened ->
            runCatching { untilValue("a copied arena to open", COPY_WAIT_SECONDS) { opened.games.firstOrNull() } }.getOrNull()
        }
        val copies = when {
            !copiesSupported -> "no copies on this server"
            copy == null -> "no copy could be made (${copied?.lastFailure?.message})"
            else -> "copy ${copiesOf(id).map { it.name }} loaded"
        }
        before = "alpha in ${service.gameOf(playing)?.name}, beta queued, $copies"
    } catch (failure: Exception) {
        results[CLOSING] = "FAIL: the setup did not hold: ${failure::class.simpleName}: ${failure.message}"
        return false
    }
    val watch = ClosingWatch(plugin, service, playing, waiting, before, results, resultsFile)
    // The plugin's class loader closes with it: every class the watch needs afterwards is loaded by running it once now.
    watch.rehearse()
    results[CLOSING] = "FAIL: the check after closing never finished"
    results.write(resultsFile)
    thread(name = "games-closing", block = watch::run)
    Bukkit.getGlobalRegionScheduler().run(plugin) { Bukkit.getPluginManager().disablePlugin(plugin) }
    return true
}

/** Looks at what the plugin left once it is disabled, from a thread of its own, and stops the server whatever it finds. */
private class ClosingWatch(
    private val plugin: Plugin,
    private val service: Games,
    private val playing: UUID,
    private val waiting: UUID,
    private val before: String,
    private val results: Scenarios,
    private val file: File,
) {
    fun leftovers(): List<String> = buildList {
        service.gameOf(playing)?.let { add("alpha is still in ${it.name}") }
        service.gameOf(waiting)?.let { add("beta is in ${it.name}") }
        service.running.forEach { add("${it.name} is still running") }
    }

    private fun verdict(left: List<String>): String =
        if (left.isEmpty()) "PASS ($before; afterwards no game, player or queue is left)" else "FAIL: after the scope closed, $left remain ($before)"

    fun rehearse() {
        leftovers()
        verdict(emptyList())
        verdict(listOf("a"))
        results.write(file.resolveSibling("closing-rehearsal.properties"))
        file.resolveSibling("closing-rehearsal.properties").delete()
    }

    fun run() {
        try {
            val deadline = System.nanoTime() + CLOSE_DEADLINE_NANOS
            var left = listOf("the plugin never disabled")
            while (System.nanoTime() < deadline) {
                left = if (plugin.isEnabled) listOf("the plugin never disabled") else leftovers()
                if (left.isEmpty()) break
                Thread.sleep(POLL_MILLIS)
            }
            results[CLOSING] = verdict(left)
            results.write(file)
        } finally {
            Bukkit.shutdown()
        }
    }
}
