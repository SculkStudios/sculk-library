@file:OptIn(SculkExperimental::class)

package studio.sculk.paper

import org.bukkit.entity.Player
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityEvent
import org.bukkit.event.inventory.InventoryEvent
import org.bukkit.event.player.PlayerEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.event.listen
import studio.sculk.event.node
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** This plugin's [PlayerScopes], made on first use and closed with the runtime. */
@SculkExperimental
public fun PlayerScopes(runtime: PaperRuntime): PlayerScopes =
    runtime.service(PlayerScopes::class) { PlayerScopes(runtime, runtime.events) }

/**
 * A scope per online player, for state and handlers that must not outlive the player's session: it
 * is a child of the plugin scope, opened on first use and closed when the player quits, after every
 * quit handler but this plugin's MONITOR ones. Thread-safe.
 *
 * ```kotlin
 * val sessions = PlayerScopes(sculk)
 * sessions.events(player).listen<PlayerMoveEvent> { event -> trail.add(event.to) }
 * ```
 */
@SculkExperimental
public class PlayerScopes internal constructor(private val runtime: PaperRuntime, private val events: SculkEvents) {
    private val scopes = ConcurrentHashMap<UUID, SculkScope>()

    // From the first quit handler until a tick after the quit, so a handler running late in the quit
    // event cannot open a scope that nothing would ever close.
    private val leaving = ConcurrentHashMap.newKeySet<UUID>()

    init {
        events.listen<PlayerQuitEvent>(EventPriority.LOWEST, includeCancelled = true) { leaving += it.player.uniqueId }
        events.listen<PlayerQuitEvent>(EventPriority.MONITOR, includeCancelled = true) { event -> close(event.player.uniqueId) }
        events.listen<PlayerJoinEvent>(EventPriority.LOWEST, includeCancelled = true) { leaving -= it.player.uniqueId }
    }

    /**
     * The scope of [player]'s current session. Throws [IllegalStateException] for a player who is not
     * online or is quitting, as nothing would close the scope.
     */
    public fun of(player: Player): SculkScope {
        val id = player.uniqueId
        check(isPresent(player)) { "${player.name} is not online, so a session scope for them would never close." }
        val scope = scopes.computeIfAbsent(id) { runtime.scope.child("player/${player.name}") }
        if (!isPresent(player)) {
            if (scopes.remove(id, scope)) scope.close()
            throw IllegalStateException("${player.name} left while their session scope was being opened.")
        }
        return scope
    }

    /** The open session scopes, for diagnostics. */
    public val open: Int get() = scopes.size

    /**
     * Events about [player] only, whose handlers end with the player's session: player events, events
     * of the player as an entity, the player's inventory views and the blocks they break and place.
     * Events about nobody in particular never reach it.
     */
    public fun events(player: Player): SculkEvents {
        val id = player.uniqueId
        return events.node(of(player)) { event -> subjectOf(event) == id }
    }

    private fun isPresent(player: Player): Boolean = player.isOnline && player.uniqueId !in leaving

    private fun close(id: UUID) {
        try {
            scopes.remove(id)?.close()
        } finally {
            forgetLater(id)
        }
    }

    private fun forgetLater(id: UUID) {
        val executor = runtime.scope.execution.executor
        val forget = object : SculkExecutor.Work {
            override fun run() {
                leaving -= id
            }
        }
        try {
            executor.schedule(ExecutionContext.Global, 1, forget)
        } catch (stopping: IllegalStateException) {
            leaving -= id
        }
    }

    private fun subjectOf(event: Any): UUID? = when (event) {
        is PlayerEvent -> event.player.uniqueId
        is EntityEvent -> event.entity.uniqueId
        is InventoryEvent -> event.view.player.uniqueId
        is BlockBreakEvent -> event.player.uniqueId
        is BlockPlaceEvent -> event.player.uniqueId
        else -> null
    }
}
