package studio.sculk.resourcepack.velocity

import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.player.ResourcePackInfo
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.EventPriority
import studio.sculk.execution.SculkScope
import studio.sculk.resourcepack.PackAttempt
import studio.sculk.resourcepack.PackDescriptor
import studio.sculk.resourcepack.PackIds
import studio.sculk.resourcepack.PackStack
import studio.sculk.resourcepack.PackState
import studio.sculk.resourcepack.TrackedAttempt
import studio.sculk.resourcepack.trackedAttempt
import studio.sculk.text.Text
import studio.sculk.velocity.VelocityRuntime
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Packs the proxy itself offers, on top of whatever each backend sends (ADR-0043). A proxy pack keeps
 * its place across server switches, where a backend's pack is replaced by the next backend's.
 *
 * Give proxy packs ids from [PackIds.proxy]: an id a backend also uses would make the client replace
 * one pack with the other, so [PackStack.offer] refuses an id the player holds from a backend with
 * [IllegalArgumentException]. Statuses come from Velocity's `PlayerResourcePackStatusEvent`, matched
 * by pack id. Thread-safe; Velocity sends from any thread. Ends when [scope] closes.
 */
@SculkExperimental
public class VelocityPacks(
    private val runtime: VelocityRuntime,
    private val scope: SculkScope = runtime.scope,
    private val text: Text = Text.DEFAULT,
) {
    private val stacks = ConcurrentHashMap<UUID, ProxyStack>()

    init {
        val events = runtime.events
        scope.resources.own(
            events.listen(PlayerResourcePackStatusEvent::class, EventPriority.MONITOR, true) { event ->
                val id = event.packId ?: return@listen
                stacks[event.player.uniqueId]?.report(id, event.status.toState())
            },
        )
        scope.resources.own(
            events.listen(DisconnectEvent::class, EventPriority.MONITOR, true) { event ->
                stacks.remove(event.player.uniqueId)?.end()
            },
        )
        scope.resources.onClose {
            stacks.values.forEach { it.end() }
            stacks.clear()
        }
    }

    /** The proxy packs offered to [player], created on first use. */
    public fun stack(player: Player): PackStack = stacks.computeIfAbsent(player.uniqueId) { ProxyStack(player) }

    /** The proxy packs offered to the player with [playerId], or null when none were. */
    public fun stack(playerId: UUID): PackStack? = stacks[playerId]

    private inner class ProxyStack(private val player: Player) : PackStack {
        override val playerId: UUID get() = player.uniqueId
        private val latest = LinkedHashMap<UUID, TrackedAttempt>()

        override val attempts: List<PackAttempt> get() = synchronized(latest) { latest.values.toList() }

        override fun attempt(id: UUID): PackAttempt? = synchronized(latest) { latest[id] }

        override fun offer(pack: PackDescriptor): PackAttempt {
            val fromBackend = (player.appliedResourcePacks + player.pendingResourcePacks)
                .any { it.id == pack.id && it.originalOrigin == ResourcePackInfo.Origin.DOWNSTREAM_SERVER }
            require(!fromBackend) { "Pack ${pack.id} is a backend's; give proxy packs ids from PackIds.proxy." }
            val attempt = trackedAttempt(pack)
            if (scope.isClosed || !player.isActive) {
                attempt.advance(PackState.DISCONNECTED)
                return attempt
            }
            synchronized(latest) { latest.put(pack.id, attempt) }?.advance(PackState.DISCARDED)
            val info = runtime.proxy.createResourcePackBuilder(pack.url.toString())
                .setId(pack.id)
                .setHash(HexFormat.of().parseHex(pack.sha1.hex))
                .setShouldForce(pack.required)
            pack.prompt?.let { info.setPrompt(text.render(it, "player" to player.username)) }
            player.sendResourcePackOffer(info.build())
            return attempt
        }

        override fun remove(id: UUID): Boolean {
            val attempt = synchronized(latest) { latest[id] } ?: return false
            attempt.advance(PackState.REMOVED)
            player.removeResourcePacks(id)
            return true
        }

        fun report(id: UUID, state: PackState) {
            synchronized(latest) { latest[id] }?.advance(state)
        }

        fun end() {
            synchronized(latest) { latest.values.toList() }.forEach { it.advance(PackState.DISCONNECTED) }
        }
    }
}

internal fun PlayerResourcePackStatusEvent.Status.toState(): PackState = when (this) {
    PlayerResourcePackStatusEvent.Status.ACCEPTED -> PackState.ACCEPTED
    PlayerResourcePackStatusEvent.Status.DOWNLOADED -> PackState.DOWNLOADED
    PlayerResourcePackStatusEvent.Status.SUCCESSFUL -> PackState.LOADED
    PlayerResourcePackStatusEvent.Status.DECLINED -> PackState.DECLINED
    PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD -> PackState.FAILED_DOWNLOAD
    PlayerResourcePackStatusEvent.Status.INVALID_URL -> PackState.INVALID_URL
    PlayerResourcePackStatusEvent.Status.FAILED_RELOAD -> PackState.FAILED_RELOAD
    PlayerResourcePackStatusEvent.Status.DISCARDED -> PackState.DISCARDED
}
