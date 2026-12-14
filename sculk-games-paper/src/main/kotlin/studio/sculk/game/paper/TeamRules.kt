package studio.sculk.game.paper

import io.papermc.paper.event.player.AsyncChatEvent
import net.kyori.adventure.text.TextReplacementConfig
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import studio.sculk.game.Games
import java.util.UUID
import java.util.regex.Pattern

internal object TeamChat {
    /** Who hears a chat message: everyone, or only the team members in [members]. */
    sealed interface Audience {
        data object Everyone : Audience

        data object Shout : Audience

        data class Team(val members: Set<UUID>) : Audience
    }

    fun audience(games: Games, sender: UUID, message: String, shoutPrefix: String): Audience {
        val team = games.gameOf(sender)?.participant(sender)?.team ?: return Audience.Everyone
        if (shoutPrefix.isNotEmpty() && message.startsWith(shoutPrefix)) return Audience.Shout
        return Audience.Team(team.members.mapTo(HashSet()) { it.id })
    }

    // AsyncChatEvent fires off the tick threads; games and participants are read lock-free, so this is safe there.
    fun route(games: Games, shoutPrefix: String, event: AsyncChatEvent) {
        val plain = PlainTextComponentSerializer.plainText().serialize(event.message())
        when (val audience = audience(games, event.player.uniqueId, plain, shoutPrefix)) {
            Audience.Everyone -> Unit

            Audience.Shout -> event.message(
                event.message().replaceText(
                    TextReplacementConfig.builder().match("^" + Pattern.quote(shoutPrefix)).once().replacement("").build(),
                ),
            )

            is Audience.Team -> event.viewers().removeIf { viewer -> viewer is Player && viewer.uniqueId !in audience.members }
        }
    }
}

internal object FriendlyFire {
    /**
     * Whether a hit from [attacker] on [victim] is refused: a spectator of a game hits nobody, and a
     * player never hurts a teammate unless the game allows friendly fire.
     */
    fun blocks(games: Games, attacker: UUID, victim: UUID): Boolean {
        val game = games.gameOf(attacker) ?: return false
        val hitter = game.participant(attacker) ?: return false
        if (!hitter.isPlaying) return true
        if (attacker == victim) return false
        val target = game.participant(victim) ?: return false
        val rules = game.spec.teams ?: return false
        val team = hitter.team
        return !rules.friendlyFire && team != null && team === target.team
    }
}
