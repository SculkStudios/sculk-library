package studio.sculk.resourcepack

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent
import kotlinx.coroutines.CoroutineStart
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.resource.ResourcePackCallback
import net.kyori.adventure.resource.ResourcePackInfo
import net.kyori.adventure.resource.ResourcePackRequest
import net.kyori.adventure.resource.ResourcePackStatus
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerResourcePackStatusEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.getOrNull
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

/**
 * Resource packs for [runtime]'s plugin, ending when [scope] closes: the plugin's own scope unless
 * given a shorter one. [joinPacks] go to every player who connects from now on; prompts and kick
 * messages render through [text]. The [ResourcePacks.delivery] path is picked by probing Paper's API.
 */
@SculkExperimental
public fun ResourcePacks(
    runtime: PaperRuntime,
    joinPacks: List<JoinPack> = emptyList(),
    scope: SculkScope = runtime.scope,
    text: Text = Text.DEFAULT,
): ResourcePacks = PaperResourcePacks(runtime, scope.child("resource-packs"), joinPacks.toList(), text, PackAdapters.configuration())

/** The [ResourcePacks] stack of [player], or null when they are not online. */
@SculkExperimental
public fun ResourcePacks.stack(player: Player): PackStack? = stack(player.uniqueId)

/** What a policy decides once a join pack is terminal, or timed out when its state is null. */
internal sealed interface Verdict {
    data object Admit : Verdict

    data class Kick(val message: String, val state: String) : Verdict

    companion object {
        fun of(policy: RequiredPackPolicy, state: PackState?): Verdict = when (policy) {
            RequiredPackPolicy.Allow, is RequiredPackPolicy.Hold -> Admit
            is RequiredPackPolicy.Kick -> if (state == PackState.LOADED) Admit else Kick(policy.message, state?.name ?: "TIMED_OUT")
        }
    }
}

internal fun RequiredPackPolicy.waitMillis(): Long? = when (this) {
    RequiredPackPolicy.Allow -> null
    is RequiredPackPolicy.Hold -> timeout.inWholeMilliseconds
    is RequiredPackPolicy.Kick -> timeout.inWholeMilliseconds
}

internal fun ResourcePackStatus.toState(): PackState = when (this) {
    ResourcePackStatus.ACCEPTED -> PackState.ACCEPTED
    ResourcePackStatus.DOWNLOADED -> PackState.DOWNLOADED
    ResourcePackStatus.SUCCESSFULLY_LOADED -> PackState.LOADED
    ResourcePackStatus.DECLINED -> PackState.DECLINED
    ResourcePackStatus.FAILED_DOWNLOAD -> PackState.FAILED_DOWNLOAD
    ResourcePackStatus.INVALID_URL -> PackState.INVALID_URL
    ResourcePackStatus.FAILED_RELOAD -> PackState.FAILED_RELOAD
    ResourcePackStatus.DISCARDED -> PackState.DISCARDED
}

internal fun PlayerResourcePackStatusEvent.Status.toState(): PackState = when (this) {
    PlayerResourcePackStatusEvent.Status.ACCEPTED -> PackState.ACCEPTED
    PlayerResourcePackStatusEvent.Status.DOWNLOADED -> PackState.DOWNLOADED
    PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED -> PackState.LOADED
    PlayerResourcePackStatusEvent.Status.DECLINED -> PackState.DECLINED
    PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD -> PackState.FAILED_DOWNLOAD
    PlayerResourcePackStatusEvent.Status.INVALID_URL -> PackState.INVALID_URL
    PlayerResourcePackStatusEvent.Status.FAILED_RELOAD -> PackState.FAILED_RELOAD
    PlayerResourcePackStatusEvent.Status.DISCARDED -> PackState.DISCARDED
}

internal class PaperResourcePacks(
    private val runtime: PaperRuntime,
    private val scope: SculkScope,
    override val joinPacks: List<JoinPack>,
    private val text: Text,
    configuration: ConfigurationAdapter?,
) : ResourcePacks {
    override val delivery: PackDelivery = if (configuration != null) PackDelivery.CONFIGURATION else PackDelivery.JOIN

    private val stacks = ConcurrentHashMap<UUID, PlayerStack>()

    // Players held on the join path until their waiting join packs are terminal.
    private val held = ConcurrentHashMap.newKeySet<UUID>()
    private val listener = PackListener()

    init {
        require(joinPacks.map { it.pack.id }.toSet().size == joinPacks.size) { "Two join packs share an id; each pack needs its own." }
        val plugin = runtime.plugin
        plugin.server.pluginManager.registerEvents(listener, plugin)
        configuration?.let { adapter -> scope.resources.own(adapter.install(plugin, ::configure)) }
        scope.resources.onClose {
            HandlerList.unregisterAll(listener)
            held.clear()
            stacks.values.forEach { it.end(PackState.DISCONNECTED) }
            stacks.clear()
        }
    }

    override fun stack(playerId: UUID): PackStack? = stacks[playerId]

    // Paper's configuration thread, which may block: the client stays on the loading screen meanwhile.
    private fun configure(connection: ConfiguringConnection) {
        val id = connection.playerId ?: return
        if (joinPacks.isEmpty() || scope.isClosed) return
        // A reconfiguration of a player already in the world keeps the stack it has.
        if (stacks[id]?.player != null) return
        val name = connection.playerName ?: id.toString()
        val stack = PlayerStack(id, name).also { it.audience = connection.audience }
        stacks.put(id, stack)?.end(PackState.DISCONNECTED)
        val attempts = joinPacks.map { join -> join to stack.offerNow(join.pack) }
        for ((join, attempt) in attempts) {
            val wait = join.policy.waitMillis() ?: continue
            val state = waitWhileConnected(connection, attempt, wait)
            if (!connection.isConnected) {
                stack.end(PackState.DISCONNECTED)
                stacks.remove(id, stack)
                return
            }
            val verdict = Verdict.of(join.policy, state)
            if (verdict is Verdict.Kick) {
                connection.disconnect(kickMessage(verdict, name))
                stack.end(PackState.DISCONNECTED)
                stacks.remove(id, stack)
                return
            }
        }
    }

    private fun waitWhileConnected(connection: ConfiguringConnection, attempt: Attempt, millis: Long): PackState? {
        val deadline = System.nanoTime() + millis * NANOS_PER_MILLI
        while (true) {
            val left = (deadline - System.nanoTime()) / NANOS_PER_MILLI
            if (left <= 0 || !connection.isConnected) return attempt.state.takeIf { it.isTerminal }
            attempt.block(minOf(left, POLL_MILLIS))?.let { return it }
        }
    }

    private fun kickMessage(verdict: Verdict.Kick, name: String): Component = text.render(
        verdict.message,
        "player" to name,
        "state" to verdict.state,
    )

    // The player's own thread. On the configuration path the stack exists and its join packs are settled.
    private fun joined(player: Player) {
        if (scope.isClosed) return
        val stack = stacks.compute(player.uniqueId) { _, existing ->
            (existing ?: PlayerStack(player.uniqueId, player.name)).also {
                it.player = player
                it.audience = player
            }
        } ?: return
        if (delivery != PackDelivery.JOIN || joinPacks.isEmpty()) return
        val attempts = joinPacks.map { join -> join to stack.offerNow(join.pack) }
        val waiting = attempts.filter { (join, _) -> join.policy.waitMillis() != null }
        if (waiting.isEmpty()) return
        held += player.uniqueId
        scope.launch {
            var verdict: Verdict = Verdict.Admit
            for ((join, attempt) in waiting) {
                val state = attempt.await((join.policy.waitMillis() ?: 0L).milliseconds).getOrNull()
                val next = Verdict.of(join.policy, state)
                if (next is Verdict.Kick) {
                    verdict = next
                    break
                }
            }
            held -= player.uniqueId
            if (verdict is Verdict.Kick && stacks[player.uniqueId] === stack) {
                val message = kickMessage(verdict, player.name)
                scope.launch(scope.execution.dispatcher(ExecutionContext.Entity(player.ref))) { player.kick(message) }
            }
        }
    }

    private fun left(id: UUID) {
        held -= id
        stacks.remove(id)?.end(PackState.DISCONNECTED)
    }

    private inner class PlayerStack(override val playerId: UUID, private val name: String) : PackStack {
        @Volatile var player: Player? = null

        @Volatile var audience: Audience? = null

        // Insertion-ordered by first offer; guarded by itself.
        private val latest = LinkedHashMap<UUID, Attempt>()

        override val attempts: List<PackAttempt> get() = synchronized(latest) { latest.values.toList() }

        override fun attempt(id: UUID): PackAttempt? = synchronized(latest) { latest[id] }

        fun report(id: UUID, state: PackState) {
            synchronized(latest) { latest[id] }?.advance(state)
        }

        fun end(state: PackState) {
            synchronized(latest) { latest.values.toList() }.forEach { it.advance(state) }
        }

        override fun offer(pack: PackDescriptor): PackAttempt {
            if (stacks[playerId] !== this || scope.isClosed) return Attempt(pack).also { it.advance(PackState.DISCONNECTED) }
            val online = player
            if (online == null) return offerNow(pack)
            val attempt = record(pack)
            scope.launch(scope.execution.dispatcher(ExecutionContext.Entity(online.ref)), CoroutineStart.DEFAULT) { send(attempt) }
            return attempt
        }

        // On a thread that may send to the audience: the player's own, or the configuration thread.
        fun offerNow(pack: PackDescriptor): Attempt = record(pack).also(::send)

        private fun record(pack: PackDescriptor): Attempt {
            val attempt = Attempt(pack)
            val previous = synchronized(latest) { latest.put(pack.id, attempt) }
            previous?.advance(PackState.DISCARDED)
            return attempt
        }

        private fun send(attempt: Attempt) {
            val target = audience ?: return
            val pack = attempt.pack
            val request = ResourcePackRequest.resourcePackRequest()
                .packs(ResourcePackInfo.resourcePackInfo(pack.id, pack.url, pack.sha1.hex))
                .required(pack.required)
                .replace(false)
                .callback(ResourcePackCallback { _, status, _ -> attempt.advance(status.toState()) })
            pack.prompt?.let { request.prompt(text.render(it, "player" to name)) }
            target.sendResourcePacks(request.build())
        }

        override fun remove(id: UUID): Boolean {
            val attempt = synchronized(latest) { latest[id] } ?: return false
            attempt.advance(PackState.REMOVED)
            val online = player
            if (online != null) {
                scope.launch(scope.execution.dispatcher(ExecutionContext.Entity(online.ref))) { online.removeResourcePacks(id) }
            } else {
                audience?.removeResourcePacks(id)
            }
            return true
        }

        override fun toString(): String = "PackStack($name, ${attempts.size} packs)"
    }

    private inner class PackListener : Listener {
        @EventHandler(priority = EventPriority.LOWEST)
        fun onJoin(event: PlayerJoinEvent) = joined(event.player)

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) = left(event.player.uniqueId)

        // Also the end of a connection that never reached the world, such as one closed while configuring.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onClose(event: PlayerConnectionCloseEvent) = left(event.playerUniqueId)

        // The Adventure callback already reports offers sent here; this also covers a status that
        // reaches Bukkit without one, and repeats are ignored by the state machine.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onStatus(event: PlayerResourcePackStatusEvent) {
            stacks[event.player.uniqueId]?.report(event.id, event.status.toState())
        }

        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        fun onMove(event: PlayerMoveEvent) {
            if (event.player.uniqueId !in held) return
            val from = event.from
            val to = event.to
            if (from.x != to.x || from.y != to.y || from.z != to.z) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        fun onInteract(event: PlayerInteractEvent) {
            if (event.player.uniqueId in held) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        fun onInteractEntity(event: PlayerInteractEntityEvent) {
            if (event.player.uniqueId in held) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        fun onDrop(event: PlayerDropItemEvent) {
            if (event.player.uniqueId in held) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        fun onCommand(event: PlayerCommandPreprocessEvent) {
            if (event.player.uniqueId in held) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        fun onDamage(event: EntityDamageEvent) {
            if (event.entity.uniqueId in held) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        fun onAttack(event: EntityDamageByEntityEvent) {
            if (event.damager.uniqueId in held) event.isCancelled = true
        }
    }

    override fun toString(): String = "ResourcePacks($delivery, ${joinPacks.size} join packs, ${stacks.size} players)"

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
        const val POLL_MILLIS = 250L
    }
}
