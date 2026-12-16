@file:OptIn(SculkInternal::class)

package studio.sculk.game.paper

import io.papermc.paper.event.player.AsyncChatEvent
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.GameMode
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.event.EventPriority
import studio.sculk.event.listen
import studio.sculk.game.GameMember
import studio.sculk.game.Games
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.runtime.PlatformInfo

/**
 * How a countdown shows on Paper: a boss bar for everyone in the game while it runs, and a title and
 * a sound on the seconds in [announce]. Templates are MiniMessage with the placeholders `<label>`
 * (the countdown's label, or [defaultLabel] when it has none), `<seconds>` and `<needed>`, the players
 * a paused countdown waits for; values are inserted unparsed.
 */
@SculkExperimental
public data class CountdownDisplay(
    /** Whether a boss bar shows the countdown. */
    public val bossBar: Boolean = true,
    public val bossBarColor: BossBar.Color = BossBar.Color.GREEN,
    public val bossBarPausedColor: BossBar.Color = BossBar.Color.YELLOW,
    public val running: String = "<primary><label></primary> <seconds>s",
    public val paused: String = "<muted>Waiting for <needed> more player(s)",
    public val defaultLabel: String = "Starting in",
    /** The seconds left at which a title and the sound play; empty for neither. */
    public val announce: Set<Int> = setOf(60, 30, 10, 5, 4, 3, 2, 1),
    public val title: String = "<primary><seconds>",
    public val subtitle: String = "<muted><label>",
    /** Played on each announced second, or null for silence. */
    public val sound: Sound? = Sound.sound(Key.key("block.note_block.hat"), Sound.Source.MASTER, 1f, 1f),
)

/**
 * How games treat players on Paper. Joining saves [saved] of the player and, unless [reset] is empty,
 * gives them a clean start in those parts; leaving, being kicked or the game ending puts everything
 * saved back. The location is also written to the player's data, so a player whose game ended while
 * they were away, or whose server stopped mid-game, is sent back on their next join, or on a later one
 * while that world is not loaded. A player who joins another game before they got back is still owed the
 * first place: leaving that game sends them there, or to where it found them until that world is loaded.
 */
@SculkExperimental
public data class PaperGameSettings(
    /** What joining saves and leaving restores. */
    public val saved: Set<PlayerPart> = PlayerPart.ALL,
    /** What joining clears; see [PlayerSnapshot.reset]. */
    public val reset: Set<PlayerPart> = PlayerPart.ALL - PlayerPart.LOCATION - PlayerPart.GAME_MODE,
    /** The game mode of players, or null to leave theirs. */
    public val playerMode: GameMode? = GameMode.ADVENTURE,
    /** The game mode of spectators and eliminated players, or null to leave theirs. */
    public val spectatorMode: GameMode? = GameMode.SPECTATOR,
    public val countdown: CountdownDisplay = CountdownDisplay(),
    /** Whether players on a team chat with their team only, unless the message starts with [shoutPrefix]. */
    public val teamChat: Boolean = true,
    /** Starts a message every player hears; removed from the message. */
    public val shoutPrefix: String = "!",
)

/**
 * This plugin's games on Paper, Folia and Canvas, made on first use with [settings] and closed with
 * the runtime. Start games and pools through [games]: a quit counts as a disconnect and a join as a return, joining players are saved and
 * restored as [PaperGameSettings] says, countdowns show as [CountdownDisplay] says, team chat stays
 * within the team and teammates cannot hurt each other unless the spec allows friendly fire. Game
 * events reach a state's handlers when they are about one of the game's participants: player events,
 * entity events of the player, their inventory views, the blocks they break and place.
 *
 * Throws [IllegalStateException] when it already exists with other [settings]; pass the same on
 * every call, or none.
 */
@SculkExperimental
public fun PaperGames(runtime: PaperRuntime, settings: PaperGameSettings? = null): PaperGames {
    val service = runtime.service(PaperGames::class) { PaperGames(runtime, settings ?: PaperGameSettings()) }
    requireSameOption("PaperGames", "settings", settings, service.settings)
    return service
}

/** [player] as a game member, whose permissions are the player's own. */
@SculkExperimental
public fun GameMember.Companion.of(player: Player): GameMember = PlayerMember(player)

/** The games of one plugin on Paper; see [PaperGames]. Thread-safe. */
@SculkExperimental
public class PaperGames internal constructor(runtime: PaperRuntime, public val settings: PaperGameSettings) {
    private val host = PaperGameHost(runtime, settings)

    /** Starts games and pools; owned by the plugin's scope. */
    public val games: Games = Games(runtime.scope, host)

    init {
        val events = runtime.events
        // Before PlayerScopes closes the player's session, so game handlers still see the participant.
        events.listen<PlayerQuitEvent>(EventPriority.LOW, includeCancelled = true) { event ->
            host.quit(event.player) { games.disconnected(event.player.uniqueId) }
        }
        // Before any handler of the event can have a game teleport the player.
        if (runtime.platform.kind == PlatformInfo.Kind.CANVAS) {
            events.listen<PlayerJoinEvent>(EventPriority.LOWEST) { event -> host.loggingIn(event.player) }
        }
        events.listen<PlayerJoinEvent>(EventPriority.NORMAL) { event ->
            if (games.reconnected(PlayerMember(event.player)) == null) host.sendBack(event.player)
        }
        if (settings.teamChat) {
            events.listen<AsyncChatEvent>(EventPriority.LOW) { event -> TeamChat.route(games, settings.shoutPrefix, event) }
        }
        events.listen<EntityDamageByEntityEvent>(EventPriority.LOW) { event ->
            val attacker = when (val damager = event.damager) {
                is Player -> damager
                is Projectile -> damager.shooter as? Player
                else -> null
            }
            if (attacker != null && FriendlyFire.blocks(games, attacker.uniqueId, event.entity.uniqueId)) event.isCancelled = true
        }
    }
}

internal class PlayerMember(private val player: Player) : GameMember {
    override val id = player.uniqueId
    override val name: String = player.name

    override fun hasPermission(permission: String): Boolean = player.hasPermission(permission)

    override fun equals(other: Any?): Boolean = other is GameMember && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = name
}
