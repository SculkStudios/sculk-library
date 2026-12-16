@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.games

import org.bukkit.GameMode
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.delayTicks
import studio.sculk.game.Game
import studio.sculk.game.RejoinPolicy
import studio.sculk.game.gameSpec
import studio.sculk.game.paper.arena
import studio.sculk.game.paper.eachPlayer
import studio.sculk.game.paper.join
import studio.sculk.getOrThrow
import studio.sculk.world.WorldKeys
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal const val SAVED = "joining-saves-and-clears-a-player-and-leaving-or-the-end-gives-everything-back"
internal const val KIT = "a-kit-reaches-only-the-players-still-in-the-game"
internal const val REJOINED = "a-player-back-within-the-rejoin-time-is-in-the-game-again"
internal const val RETURNED = "a-player-back-after-the-game-ended-is-where-they-were-with-their-own-items"

private const val GAME_HEALTH = 20.0
private const val GAME_FOOD = 20
private const val KIT_ITEM = "NETHERITE_SWORD x1"

/** A game that takes players in its lobby and has a state to move on to. */
internal fun lobbyGame(id: String, max: Int = 4, policy: RejoinPolicy = RejoinPolicy.Never) = gameSpec<Phase>(id, Phase.Lobby) {
    players(min = 1, max = max)
    rejoin = policy
    state(Phase.Playing) {}
}

private fun Seen.sameStateAs(own: Seen): Boolean =
    mode == own.mode && health == own.health && food == own.food && level == own.level && items == own.items && near(own)

private fun Seen.isClearedForTheGame(): Boolean =
    mode == GameMode.ADVENTURE && items.isEmpty() && health == GAME_HEALTH && food == GAME_FOOD && level == 0

internal suspend fun Suite.savedAndRestored() = verdict(SAVED) {
    val found = Findings()
    val own = alpha.prepare(overworld, 60.5, 60.5)
    found.note("own state: $own")
    inGame("s2-arena", lobbyGame("saved-player"), copied = false) { game, _ ->
        val arena = checkNotNull(game.arena) { "the game has no arena" }
        val lobby = checkNotNull(arena.location(checkNotNull(arena.spec.lobby))) { "the arena's world is not loaded" }
        listOf("leaving the game", "the game ending").forEachIndexed { round, how ->
            game.join(alpha.player).getOrThrow()
            until("alpha to be cleared and at the lobby after joining ($how)", saw = this::states) {
                alpha.look().let { it.isClearedForTheGame() && it.near(lobby) }
            }
            val inside = alpha.look()
            found.expect(inside.owedReturn?.startsWith("${own.world}|") == true, "joining wrote where alpha was found ($how)") { "${inside.owedReturn}" }
            if (round == 0) game.leave(alpha.id) else game.end()
            until("alpha to have everything back after $how", saw = this::states) { alpha.look().sameStateAs(own) }
            until("the return point to be erased after $how", saw = this::states) { alpha.look().owedReturn == null }
            found.expect(game.participant(alpha.id) == null, "alpha is no longer a participant after $how")
            found.note("after $how: ${alpha.look()}")
        }
    }
    found.verdict()
}

internal suspend fun Suite.kitForThoseStaying() = verdict(KIT) {
    val found = Findings()
    val ownAlpha = alpha.prepare(overworld, 60.5, 60.5)
    val ownBeta = beta.prepare(overworld, -60.5, 60.5)
    val plan = AtomicReference<(Game<Phase>) -> Unit> {}
    val spec = gameSpec<Phase>("kit-game", Phase.Lobby) {
        players(min = 1, max = 2)
        state(Phase.Playing) { onEnter { plan.get().invoke(game) } }
    }
    fun giveKit(game: Game<Phase>) = game.eachPlayer(sculk) { _, player -> player.inventory.addItem(kit()) }
    val variants = listOf(
        "leaving right after the kit was asked for, in the same handler" to { game: Game<Phase> ->
            giveKit(game)
            game.leave(beta.id)
        },
        "leaving right before the kit was asked for, in the same handler" to { game: Game<Phase> ->
            game.leave(beta.id)
            giveKit(game)
        },
        "leaving from another thread as the game starts" to { game: Game<Phase> -> giveKit(game) },
    )
    variants.forEachIndexed { index, (how, handler) ->
        plan.set { game -> handler(game) }
        until("both players to have their own state before joining ($how)", saw = { "${states()}; they should be $ownAlpha and $ownBeta" }) {
            alpha.look().sameStateAs(ownAlpha) && beta.look().sameStateAs(ownBeta)
        }
        inGame("s3-arena", spec, copied = false) { game, _ ->
            game.join(alpha.player).getOrThrow()
            game.join(beta.player).getOrThrow()
            until("both players to be cleared ($how)", saw = this::states) { alpha.look().isClearedForTheGame() && beta.look().isClearedForTheGame() }
            val start = CountDownLatch(1)
            if (index == variants.lastIndex) {
                thread(isDaemon = true, name = "games-leaver") {
                    start.await()
                    game.leave(beta.id)
                }
            }
            start.countDown()
            game.transition(Phase.Playing)
            until("beta to have their own items and place back ($how)", saw = this::states) {
                game.participant(beta.id) == null && beta.look().let { it.items == ownBeta.items && it.near(ownBeta) }
            }
            until("alpha to hold the kit ($how)", saw = this::states) { alpha.look().items.containsValue(KIT_ITEM) }
            // The kit that was asked for may still be on its way to the player who left: look again after the lane has drained.
            delayTicks(SETTLE_TICKS)
            val leaver = beta.look()
            found.expect(KIT_ITEM !in leaver.items.values && leaver.sameStateAs(ownBeta), "beta kept only their own state ($how)") {
                "beta is $leaver, their own was $ownBeta"
            }
            val staying = alpha.look()
            found.expect(staying.mode == GameMode.ADVENTURE && KIT_ITEM in staying.items.values, "alpha stays in the game with the kit ($how)") { "$staying" }
            game.end()
            until("alpha to have their own state back ($how)", saw = this::states) { alpha.look().sameStateAs(ownAlpha) }
            val restored = alpha.look()
            found.expect(KIT_ITEM !in restored.items.values, "the kit left with the game ($how)") { "$restored" }
        }
    }
    found.verdict()
}

private const val SETTLE_TICKS = 10

private fun rejoinSpec(id: String) = lobbyGame(id, max = 2, policy = RejoinPolicy.Within(ticks = REJOIN_TICKS))

private const val REJOIN_TICKS = 20 * 90

internal suspend fun Suite.rejoinedWithinTime() = verdict(REJOINED) {
    val found = Findings()
    val own = alpha.prepare(overworld, 60.5, 60.5)
    inGame("s4a-arena", rejoinSpec("rejoin-in-time"), copied = false) { game, _ ->
        val arena = checkNotNull(game.arena) { "the game has no arena" }
        val arenaWorld = checkNotNull(WorldKeys.world(arena.world)) { "the arena's world is not loaded" }.key.asString()
        game.join(alpha.player).getOrThrow()
        until("alpha to be cleared", saw = this::states) { alpha.look().isClearedForTheGame() }
        game.transition(Phase.Playing)
        game.eachPlayer(sculk) { _, player -> player.inventory.addItem(kit()) }
        until("alpha to hold the kit", saw = this::states) { alpha.look().items.containsValue(KIT_ITEM) }
        val id = alpha.id
        alpha.disconnect()
        val kept = game.participant(id)
        found.expect(kept != null && !kept.isConnected, "the game keeps alpha's place while they are away") { "$kept" }
        alpha.connect()
        until("alpha to be connected in the game again", saw = this::states) { game.participant(id)?.isConnected == true }
        until("alpha to have the game's state again", saw = this::states) {
            alpha.look().let { it.mode == GameMode.ADVENTURE && it.items.values.toList() == listOf(KIT_ITEM) && it.world == arenaWorld }
        }
        found.expect(games.gameOf(id) === game, "alpha is in the game again") { "${games.gameOf(id)}" }
        found.expect(game.players.any { it.id == id }, "alpha is among the game's players")
        found.note("back in the game: ${alpha.look()}")
        game.end()
        until("alpha to have their own state back after the game", saw = this::states) { alpha.look().sameStateAs(own) }
    }
    found.verdict()
}

internal suspend fun Suite.returnedAfterTheGame() = verdict(RETURNED) {
    val found = Findings()
    val own = beta.prepare(overworld, -60.5, 60.5)
    val id = "s4b-arena"
    inGame(id, rejoinSpec("rejoin-too-late"), copied = false) { game, _ ->
        game.join(beta.player).getOrThrow()
        until("beta to be cleared", saw = this::states) { beta.look().isClearedForTheGame() }
        game.transition(Phase.Playing)
        game.eachPlayer(sculk) { _, player -> player.inventory.addItem(kit()) }
        until("beta to hold the kit", saw = this::states) { beta.look().items.containsValue(KIT_ITEM) }
        val player = beta.id
        beta.disconnect()
        game.end()
        until("the game to be over", 60, this::states) { game.isEnded }
        beta.connect()
        until("beta to be back where they were with their own items", saw = this::states) { beta.look().let { it.sameStateAs(own) } }
        until("the return point to be erased", saw = this::states) { beta.look().owedReturn == null }
        found.expect(games.gameOf(player) == null, "beta is in no game") { "${games.gameOf(player)}" }
        found.note("back: ${beta.look()}")
    }
    found.verdict()
}
