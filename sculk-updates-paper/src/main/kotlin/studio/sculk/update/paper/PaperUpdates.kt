package studio.sculk.update.paper

import org.bukkit.event.player.PlayerJoinEvent
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.EventPriority
import studio.sculk.event.listen
import studio.sculk.paper.PaperPermissionSubject
import studio.sculk.paper.PaperRuntime
import studio.sculk.update.UpdateNotices

/**
 * Tells each player who joins with the notices' permission about an available update, once per player and version
 * ([UpdateNotices.greet]). Runs on the joining player's thread, after other plugins' join handlers, and reads only
 * the cached answer. A template supplied as a function is read on that thread for each new greeting.
 * Listens until [runtime]'s scope closes or the returned handle is closed.
 */
@SculkExperimental
public fun UpdateNotices.greetOnJoin(runtime: PaperRuntime): SculkHandle =
    runtime.events.listen<PlayerJoinEvent>(EventPriority.MONITOR) { event ->
        greet(event.player, PaperPermissionSubject(event.player))
    }
