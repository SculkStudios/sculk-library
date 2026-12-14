@file:JvmName("VelocityPlayerData")

package studio.sculk.playerdata.velocity

import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.connection.PostLoginEvent
import com.velocitypowered.api.proxy.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.connection.OnFailure
import studio.sculk.connection.PreloadKey
import studio.sculk.connection.velocity.VelocityConnections
import studio.sculk.event.EventPriority
import studio.sculk.event.listen
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.playerdata.PlayerData
import studio.sculk.playerdata.PlayerDataSettings
import studio.sculk.playerdata.PlayerLeases
import studio.sculk.playerdata.PlayerSessions
import studio.sculk.playerdata.PlayerStore
import studio.sculk.velocity.VelocityRuntime
import java.util.UUID

/**
 * Opens profiles of [store] for the players of [runtime]'s proxy, owned by [scope]: usually
 * `sculk.scope`, in `start()`. A player with no saved profile gets [default] of their UUID.
 *
 * Each profile loads in `LoginEvent`, through login preloads of a [VelocityConnections] this data owns,
 * and a load that fails or runs past [PlayerDataSettings.loadTimeout] refuses the login with
 * [PlayerDataSettings.kickMessage]. From `PostLoginEvent` to `DisconnectEvent`, `profiles[player]` is
 * the player's profile on every thread. On disconnect it is saved if it changed. Players already
 * connected when it opens are loaded before this returns. With [PlayerDataSettings.handoff], profiles move
 * between proxies as [studio.sculk.playerdata.PlayerHandoff] describes, and a server id left null is the
 * network's node name or `<host>:<proxy port>`. A player reaches a proxy only after leaving the last
 * one, so here the login itself waits for the profile, and [PlayerData.onReady] handlers run in the
 * `PostLoginEvent` at `LOWEST`, on its thread.
 *
 * Fails as the store does when a connected player's profile cannot be loaded, closing what it opened.
 * Throws [IllegalStateException] when [scope] is closed.
 */
@SculkExperimental
public suspend fun <T : Any> PlayerData.Companion.open(
    scope: SculkScope,
    settings: PlayerDataSettings,
    store: PlayerStore<T>,
    runtime: VelocityRuntime,
    default: (UUID) -> T,
): SculkResult<PlayerData<T>> {
    check(!scope.isClosed) { "Scope '${scope.name}' is closed; player data opened in it would never save on close." }
    val leases = settings.handoff?.let { handoff ->
        when (val opened = PlayerLeases.open(store, handoff, runtime.proxy.boundAddress.port)) {
            is SculkResult.Success -> opened.value
            is SculkFailure -> return opened
        }
    }
    val own = scope.child("playerdata/${settings.name}")
    val sessions = PlayerSessions(own, settings, store, default, scope.failures, leases = leases)
    val log = runtime.log
    val key = PreloadKey<SculkHandle>("playerdata:${settings.name}") { it.close() }
    VelocityConnections(runtime, own).login.preload(key, settings.loadTimeout, OnFailure.Deny(settings.kickMessage)) { attempt ->
        sessions.claim(attempt.playerId).getOrThrow()
    }
    own.resources.own(
        runtime.events.listen<PostLoginEvent>(EventPriority.LOWEST) { event ->
            val player = event.player
            if (!sessions.attach(player, player.uniqueId)) {
                log.error("No '${settings.name}' profile of ${player.username} was loaded when they connected; disconnecting them.")
                player.disconnect(settings.kickMessage)
            }
        },
    )
    own.resources.own(runtime.events.listen<DisconnectEvent>(EventPriority.MONITOR) { event -> sessions.detach(event.player) })
    for (player in runtime.proxy.allPlayers.toList()) {
        val adopted = sessions.adopt(player, player.uniqueId) { player.isActive }
        if (adopted is SculkFailure) {
            own.close()
            return adopted
        }
    }
    return SculkResult.success(sessions)
}

/** The profile of [player], who is connected; see [PlayerData.get]. */
@SculkExperimental
public operator fun <T : Any> PlayerData<T>.get(player: Player): T = get(player.uniqueId)

/** Changes the profile of [player], who is connected; see [PlayerData.update]. */
@SculkExperimental
public fun <T : Any> PlayerData<T>.update(player: Player, transform: (T) -> T): T = update(player.uniqueId, transform)
