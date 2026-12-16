@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.games

import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.delayTicks
import studio.sculk.game.PoolSettings
import studio.sculk.game.QueueTicket
import studio.sculk.game.gameSpec
import studio.sculk.game.paper.arena
import studio.sculk.game.paper.enqueue
import studio.sculk.getOrThrow

internal const val QUEUE = "a-second-game-queues-until-the-first-gave-its-arena-back"

private const val HOLD_POLLS = 15

/** One arena, two games of one player each: the second player waits until the first game is over and its arena is back. */
internal suspend fun Suite.queuedUntilTheArenaIsBack() = verdict(QUEUE) {
    val found = Findings()
    val homeAlpha = alpha.prepare(overworld, 60.5, 60.5)
    val homeBeta = beta.prepare(overworld, -60.5, 60.5)
    val id = "s5-arena"
    val spec = gameSpec<Phase>("duel", Phase.Lobby) {
        players(min = 1, max = 1)
        state(Phase.Playing) {}
    }
    val pool = games.pool(spec, venues(id, copied = false), PoolSettings(maxGames = 2, idleGames = 0))
    try {
        pool.enqueue(alpha.player).getOrThrow()
        val first = untilValue("alpha to be placed in a game") { pool.games.firstOrNull { it.participant(alpha.id) != null } }
        val firstArena = checkNotNull(first.arena) { "the first game has no arena" }
        val ticket = pool.enqueue(beta.player).getOrThrow()
        found.expect(ticket is QueueTicket.Waiting && ticket.position == 1, "beta waits at position 1") { "$ticket" }
        repeat(HOLD_POLLS) {
            delayTicks(2)
            check(pool.games.size == 1) { "a second game opened while the first held the only arena: ${pool.games}" }
            check(pool.waiting.any { it.id == beta.id }) { "beta left the queue while the arena was taken" }
        }
        found.note("beta waited ${HOLD_POLLS * 2} ticks behind ${firstArena.name}")

        first.end()
        val second = untilValue("beta to be placed in a second game", 60, this::states) {
            pool.games.firstOrNull { it !== first && it.participant(beta.id) != null }
        }
        val secondArena = checkNotNull(second.arena) { "the second game has no arena" }
        found.expect(first.isEnded, "the first game ended")
        found.expect(firstArena.name == secondArena.name, "the second game plays in the arena the first gave back") {
            "${firstArena.name} then ${secondArena.name}"
        }
        val lobby = checkNotNull(secondArena.location(checkNotNull(secondArena.spec.lobby))) { "the second arena's world is not loaded" }
        until("beta to arrive at the second arena's lobby", saw = this::states) { beta.look().near(lobby) }
        until("alpha to be back where they were", saw = this::states) { alpha.look().near(homeAlpha) }
        found.expect(pool.waiting.isEmpty(), "the queue is empty") { "${pool.waiting}" }
        found.note("beta was placed in ${second.name} at ${secondArena.name}")
    } finally {
        runCatching { pool.close() }
    }
    until("beta to be back where they were", saw = this::states) { beta.look().near(homeBeta) }
    found.verdict()
}
