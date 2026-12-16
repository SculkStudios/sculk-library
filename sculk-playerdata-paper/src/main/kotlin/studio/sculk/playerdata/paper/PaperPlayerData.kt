@file:JvmName("PaperPlayerData")

package studio.sculk.playerdata.paper

import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.connection.OnFailure
import studio.sculk.connection.PreloadKey
import studio.sculk.connection.paper.PaperConnections
import studio.sculk.event.EventPriority
import studio.sculk.event.listen
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.paper.PaperRuntime
import studio.sculk.playerdata.PlayerData
import studio.sculk.playerdata.PlayerDataSettings
import studio.sculk.playerdata.PlayerLeases
import studio.sculk.playerdata.PlayerSessions
import studio.sculk.playerdata.PlayerStore
import java.util.UUID

/**
 * Opens profiles of [store] for the players of [runtime]'s server, owned by [scope]: usually
 * `sculk.scope`, in `start()`. A player with no saved profile gets [default] of their UUID.
 *
 * Each profile loads in `AsyncPlayerPreLoginEvent`, through [PaperConnections]' login preloads, so the
 * player waits on the login screen and no server thread is held; a load that fails or runs past
 * [PlayerDataSettings.loadTimeout] refuses the login with [PlayerDataSettings.kickMessage]. From the
 * `PlayerJoinEvent` at `LOWEST` until every `PlayerQuitEvent` handler has run, `profiles[player]` is the
 * player's profile on every thread, so other join and quit handlers, observers among them, may read and
 * change it. It is then saved if it changed. Players already online when it opens, after a reload, are loaded before this
 * returns. With [PlayerDataSettings.handoff], profiles move between servers as [studio.sculk.playerdata.PlayerHandoff]
 * describes, and a server id left null is the network's node name or `<host>:<server port>`.
 *
 * With handoff, a player who arrives from another server while it still holds their profile joins at
 * once, since a proxy lets that server go only after this login; `profiles.find(player)` is null until
 * the profile arrives, and one that does not arrive within [PlayerDataSettings.loadTimeout] of the join
 * disconnects them with [PlayerDataSettings.kickMessage]. [PlayerData.onReady] handlers run on the player's
 * thread: in the `PlayerJoinEvent` at `LOWEST` when the profile is there at join, otherwise when it arrives.
 *
 * Fails as the store does when an online player's profile cannot be loaded, closing what it opened.
 * Throws [IllegalStateException] when [scope] is closed.
 */
@SculkExperimental
public suspend fun <T : Any> PlayerData.Companion.open(
    scope: SculkScope,
    settings: PlayerDataSettings,
    store: PlayerStore<T>,
    runtime: PaperRuntime,
    default: (UUID) -> T,
): SculkResult<PlayerData<T>> {
    check(!scope.isClosed) { "Scope '${scope.name}' is closed; player data opened in it would never save on close." }
    val leases = settings.handoff?.let { handoff ->
        when (val opened = PlayerLeases.open(store, handoff, runtime.plugin.server.port)) {
            is SculkResult.Success -> opened.value
            is SculkFailure -> return opened
        }
    }
    val own = scope.child("playerdata/${settings.name}")
    // The binding hands the engine only the Player objects of its own join and quit events.
    val sessions = PlayerSessions(own, settings, store, default, scope.failures, leases = leases) { player, work ->
        runtime.ownerTasks.onEntity(player as Player, action = work)
    }
    val log = runtime.log
    val key = PreloadKey<SculkHandle>("playerdata:${settings.name}") { it.close() }
    own.resources.own(
        PaperConnections(runtime).login.preload(key, settings.loadTimeout, OnFailure.Deny(settings.kickMessage)) { attempt ->
            sessions.claimLogin(attempt.playerId).getOrThrow()
        },
    )
    own.resources.own(
        runtime.events.listen<PlayerJoinEvent>(EventPriority.LOWEST, includeCancelled = true) { event ->
            val player = event.player
            val attached = sessions.attach(player, player.uniqueId) { failure ->
                log.warn(
                    "The '${settings.name}' profile of ${player.name} did not arrive after they joined; disconnecting them. " +
                        failure.message,
                )
                runtime.ownerTasks.onEntity(player) { if (player.isOnline) player.kick(settings.kickMessage) }
            }
            if (!attached) {
                log.error("No '${settings.name}' profile of ${player.name} was loaded when they joined; disconnecting them.")
                player.kick(settings.kickMessage)
            }
        },
    )
    own.resources.own(
        runtime.events.listen<PlayerQuitEvent>(EventPriority.MONITOR, includeCancelled = true) { event ->
            val player = event.player
            // Other handlers at MONITOR, such as observers, may still run after this one and change the profile, which nothing
            // else holds for a player adopted below. Settled rather than the work: their scheduler usually retires first.
            runtime.ownerTasks.onEntity(player, delayTicks = 1, settled = { sessions.detach(player) }) {}
        },
    )
    for (player in runtime.plugin.server.onlinePlayers.toList()) {
        val adopted = sessions.adopt(player, player.uniqueId) { player.isOnline }
        if (adopted is SculkFailure) {
            own.close()
            return adopted
        }
    }
    return SculkResult.success(sessions)
}

/** The profile of [player], who is online; see [PlayerData.get]. */
@SculkExperimental
public operator fun <T : Any> PlayerData<T>.get(player: Player): T = get(player.uniqueId)

/** Changes the profile of [player], who is online; see [PlayerData.update]. */
@SculkExperimental
public fun <T : Any> PlayerData<T>.update(player: Player, transform: (T) -> T): T = update(player.uniqueId, transform)
