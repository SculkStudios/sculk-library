@file:OptIn(SculkInternal::class)

package studio.sculk.game.paper

import org.bukkit.Bukkit
import org.bukkit.entity.Player
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.game.Game
import studio.sculk.game.GameMember
import studio.sculk.game.GameParticipant
import studio.sculk.game.GamePool
import studio.sculk.game.QueueTicket
import studio.sculk.paper.PaperRuntime

/** The participant's player while they are online, or null. Any thread; touch the player on its own thread. */
@SculkExperimental
public val GameParticipant.player: Player? get() = Bukkit.getPlayer(id)

/** Joins [player] to this game as a player; see [Game.join]. */
@SculkExperimental
public fun Game<*>.join(player: Player): SculkResult<GameParticipant> = join(GameMember.of(player))

/** Joins [player] to this game as a spectator; see [Game.spectate]. */
@SculkExperimental
public fun Game<*>.spectate(player: Player): SculkResult<GameParticipant> = spectate(GameMember.of(player))

/** Queues [player] for this pool's next free game; see [GamePool.enqueue]. */
@SculkExperimental
public fun <S : Any> GamePool<S>.enqueue(player: Player): SculkResult<QueueTicket<S>> = enqueue(GameMember.of(player))

/**
 * Runs [action] for every connected participant of this game who is online, each on their own
 * player's thread, and returns at once: the way to give items, effects or messages to everyone in a
 * game from a handler on Folia as on Paper. It runs after the game saved and cleared a player who just
 * joined, and is skipped for one who left or disconnected before their thread got to it, so it never
 * touches what is theirs outside the game.
 */
@SculkExperimental
public fun Game<*>.eachPlayer(runtime: PaperRuntime, action: (GameParticipant, Player) -> Unit) {
    participants.filter { it.isConnected }.forEach { participant ->
        val player = participant.player ?: return@forEach
        runtime.changeParticipant(participant, player) { action(participant, player) }
    }
}

/** Whether they are still in their game, as this participant, and connected. */
internal val GameParticipant.isPresent: Boolean get() = isConnected && game.participant(id) === this

/** Runs [change] on [player]'s thread unless [participant] is gone by then; in order with the game's own changes where it has a lane. */
internal fun PaperRuntime.changeParticipant(participant: GameParticipant, player: Player, change: () -> Unit) {
    when (val host = participant.game.host) {
        is PaperGameHost -> host.change(player, participant, change)
        else -> ownerTasks.onEntity(player) { if (participant.isPresent) change() }
    }
}
