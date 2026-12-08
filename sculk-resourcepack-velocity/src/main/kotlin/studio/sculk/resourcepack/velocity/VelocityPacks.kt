package studio.sculk.resourcepack.velocity

import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.player.ResourcePackInfo
import kotlinx.coroutines.delay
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
import kotlin.time.Duration.Companion.milliseconds

/**
 * Packs the proxy itself offers, on top of whatever each backend sends (ADR-0043). A proxy pack stays
 * applied across server switches: offer it once, when the player first reaches a backend.
 *
 * Give proxy packs ids from [PackIds.proxy]: an id a backend also uses would make the client replace
 * one pack with the other, so [PackStack.offer] refuses an id the player holds from a backend with
 * [IllegalArgumentException], and likewise a pack whose SHA-1 the player already has applied under
 * another id, which Velocity refuses to send. Offering a proxy pack the player already has loaded,
 * same id and SHA-1, sends nothing and returns a [PackState.LOADED] attempt.
 *
 * Velocity can only remove a pack the client has answered; [PackStack.remove] on an unanswered offer
 * ends the attempt at once and sends the removal when the client answers, and a client that never
 * answers keeps the prompt. Statuses come from Velocity's `PlayerResourcePackStatusEvent`, matched by
 * pack id. Thread-safe; Velocity sends from any thread. Ends when [scope] closes.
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

        // Removed before the client answered: Velocity sends a removal only for a pack it holds as
        // pending or applied, which it records from the client's first answer.
        private val removeOnAnswer = ConcurrentHashMap.newKeySet<UUID>()

        override val attempts: List<PackAttempt> get() = synchronized(latest) { latest.values.toList() }

        override fun attempt(id: UUID): PackAttempt? = synchronized(latest) { latest[id] }

        override fun offer(pack: PackDescriptor): PackAttempt {
            when (val clash = clash(pack, held())) {
                Clash.BackendId -> throw IllegalArgumentException(
                    "Pack ${pack.id} is a backend's; give proxy packs ids from PackIds.proxy.",
                )

                is Clash.SameContent -> throw IllegalArgumentException(
                    "Pack ${pack.id} has the content of pack ${clash.id}, which ${player.username} has applied; Velocity sends it once.",
                )

                Clash.AlreadyLoaded -> return loaded(pack)

                null -> Unit
            }
            val attempt = trackedAttempt(pack)
            if (scope.isClosed || !player.isActive) {
                attempt.advance(PackState.DISCONNECTED)
                return attempt
            }
            val info = runtime.proxy.createResourcePackBuilder(pack.url.toString())
                .setId(pack.id)
                .setHash(HexFormat.of().parseHex(pack.sha1.hex))
                .setShouldForce(pack.required)
            pack.prompt?.let { info.setPrompt(text.render(it, "player" to player.username)) }
            removeOnAnswer.remove(pack.id)
            synchronized(latest) { latest.put(pack.id, attempt) }?.advance(PackState.DISCARDED)
            player.sendResourcePackOffer(info.build())
            return attempt
        }

        // The client shows this pack already; the attempt that loaded it stands for the new offer.
        private fun loaded(pack: PackDescriptor): PackAttempt = synchronized(latest) {
            val current = latest[pack.id]
            if (current != null && current.state == PackState.LOADED && current.pack == pack) return current
            val attempt = trackedAttempt(pack).apply { advance(PackState.LOADED) }
            latest.put(pack.id, attempt)?.advance(PackState.DISCARDED)
            attempt
        }

        private fun held(): List<HeldPack> =
            player.appliedResourcePacks.map { it.held(applied = true) } + player.pendingResourcePacks.map { it.held(applied = false) }

        override fun remove(id: UUID): Boolean {
            val attempt = synchronized(latest) { latest[id] } ?: return false
            if (attempt.state == PackState.OFFERED && player.pendingResourcePacks.none { it.id == id }) {
                removeOnAnswer += id
                attempt.advance(PackState.REMOVED)
            } else {
                attempt.advance(PackState.REMOVED)
                player.removeResourcePacks(id)
            }
            return true
        }

        fun report(id: UUID, state: PackState) {
            if (removeOnAnswer.remove(id)) removeWhenHeld(id)
            synchronized(latest) { latest[id] }?.advance(state)
        }

        // Velocity records the answer on its network thread while this event is delivered, so the pack
        // may not be held yet; a decline never is, and the wait ends.
        private fun removeWhenHeld(id: UUID) {
            if (scope.isClosed) return
            scope.launch {
                repeat(REMOVAL_CHECKS) {
                    if ((player.pendingResourcePacks + player.appliedResourcePacks).any { it.id == id }) {
                        player.removeResourcePacks(id)
                        return@launch
                    }
                    delay(REMOVAL_INTERVAL)
                }
            }
        }

        fun end() {
            synchronized(latest) { latest.values.toList() }.forEach { it.advance(PackState.DISCONNECTED) }
        }
    }
}

private const val REMOVAL_CHECKS = 40
private val REMOVAL_INTERVAL = 50.milliseconds

private fun ResourcePackInfo.held(applied: Boolean): HeldPack = HeldPack(
    id,
    hash?.let { HexFormat.of().formatHex(it) },
    originalOrigin == ResourcePackInfo.Origin.DOWNSTREAM_SERVER,
    applied,
)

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
