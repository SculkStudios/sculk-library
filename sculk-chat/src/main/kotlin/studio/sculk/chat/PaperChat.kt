package studio.sculk.chat

import io.papermc.paper.event.player.AsyncChatEvent
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.chat.SignedMessage
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Level

/**
 * The [Chat] of [runtime]'s plugin: made on the first call, the same instance on every later one, and
 * closed with the runtime, which ends its listeners and state. Players' chat goes to their focused
 * channel, [defaultChannel] until they pick another; [channels] are the others. Only the first call
 * configures it: a later call naming any option throws [IllegalStateException].
 */
@SculkExperimental
public fun Chat(
    runtime: PaperRuntime,
    defaultChannel: ChatChannel? = null,
    channels: List<ChatChannel>? = null,
    settings: ChatSettings? = null,
    text: Text? = null,
): Chat {
    var made = false
    val chat = runtime.service(ChatEngine::class) {
        made = true
        val platform = PaperChatPlatform(runtime.plugin, runtime.ownerTasks, runtime.scope.child("chat"))
        val engine = ChatEngine(
            channels.orEmpty(),
            defaultChannel ?: ChatChannel("global"),
            settings ?: ChatSettings(),
            text ?: Text.DEFAULT,
            runtime.clock,
            platform,
        )
        platform.start(engine)
        engine
    }
    check(made || listOf(defaultChannel, channels, settings, text).all { it == null }) {
        "Chat for this plugin already exists; configure it on the first call only."
    }
    return chat
}

/** The Paper `Player` behind [this], or null for a sender relayed from another server. */
@SculkExperimental
public val ChatPlayer.player: Player? get() = audience as? Player

internal class PaperChatPlayer(val player: Player, private val online: Map<UUID, PaperChatPlayer>) : ChatPlayer {
    override val id: UUID = player.uniqueId
    override val name: String = player.name
    override val displayName: Component get() = player.displayName()
    override val audience: Audience get() = player

    @Volatile override var position: ChatPosition? = null

    override fun hasPermission(node: String): Boolean = player.hasPermission(node)

    override fun canSee(other: UUID): Boolean = online[other]?.let { player.canSee(it.player) } ?: false

    fun seenAt(location: Location) {
        position = ChatPosition(location.world.name, location.x, location.y, location.z)
    }
}

internal class PaperChatPlatform(private val plugin: Plugin, private val tasks: OwnerTasks, private val scope: SculkScope) :
    ChatPlatform,
    Listener {
    // Kept from join and quit rather than read from the server, whose player maps are not meant for the chat thread.
    private val players = ConcurrentHashMap<UUID, PaperChatPlayer>()
    private val loaders = CopyOnWriteArrayList<suspend (UUID) -> Map<String, Any?>>()

    // Messages decided at LOW, waiting for MONITOR to learn whether another plugin cancelled them.
    private val pending = ConcurrentHashMap<AsyncChatEvent, Prepared>()
    private lateinit var engine: ChatEngine

    fun start(engine: ChatEngine) {
        this.engine = engine
        plugin.server.pluginManager.registerEvents(this, plugin)
        scope.resources.onClose { HandlerList.unregisterAll(this) }
        // Players already online are placed from their own thread; until then range and world filters leave them out.
        plugin.server.onlinePlayers.forEach { player ->
            track(player, locate = false).let { chatter -> onPlayer(player) { chatter.seenAt(player.location) } }
        }
    }

    override fun online(): Collection<ChatPlayer> = players.values

    override fun player(id: UUID): ChatPlayer? = players[id]

    override val console: Audience get() = plugin.server.consoleSender

    override fun notify(viewer: ChatPlayer, sound: Sound) {
        val player = (viewer as? PaperChatPlayer)?.player ?: return
        onPlayer(player) { player.playSound(sound, Sound.Emitter.self()) }
    }

    override fun delete(signature: Any) {
        plugin.server.deleteMessage(signature as SignedMessage.Signature)
    }

    override fun prefetch(loader: suspend (UUID) -> Map<String, Any?>): SculkHandle {
        loaders += loader
        players.values.forEach { load(it, loader) }
        return SculkHandle.once { loaders.remove(loader) }
    }

    override fun warn(message: String, error: Throwable?) {
        plugin.logger.log(Level.WARNING, message, error)
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onChat(event: AsyncChatEvent) {
        // Nobody tracked is a player who already left: without this the message would go out with no mute check or filter.
        val sender = players[event.player.uniqueId] ?: return run { event.isCancelled = true }
        val signed = event.signedMessage()
        when (val decision = engine.decide(sender, signed.message(), null, signed.signature())) {
            is Decision.Blocked -> {
                event.isCancelled = true
                event.player.sendMessage(engine.blockedNotice(decision.reason))
            }

            is Decision.Deliver -> {
                val message = decision.message
                if (message.rewritten && engine.settings.unsignedWhenRewritten) {
                    // Opted in: the rewritten text goes out unsigned so the original never reaches a client.
                    event.isCancelled = true
                    engine.deliverAsSystem(message)
                    engine.delivered(message, keepSignature = false)
                    return
                }
                val readers = message.recipients.mapTo(HashSet()) { it.id }
                event.viewers().removeIf { it is Player && it.uniqueId !in readers }
                // The renderer, not message(): Paper then sends the signed original with this as its display.
                event.renderer { _, _, _, viewer -> message.render((viewer as? Player)?.let { players[it.uniqueId] }) }
                pending[event] = message
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onChatDecided(event: AsyncChatEvent) {
        val message = pending.remove(event) ?: return
        if (!event.isCancelled) engine.delivered(message)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onJoin(event: PlayerJoinEvent) {
        track(event.player, locate = true)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        players.computeIfPresent(event.player.uniqueId) { id, current ->
            if (current.player !== event.player) return@computeIfPresent current
            engine.playerLeft(id)
            null
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onMove(event: PlayerMoveEvent) {
        if (event.hasChangedBlock()) players[event.player.uniqueId]?.seenAt(event.to)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onTeleport(event: PlayerTeleportEvent) {
        players[event.player.uniqueId]?.seenAt(event.to)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorld(event: PlayerChangedWorldEvent) {
        players[event.player.uniqueId]?.seenAt(event.player.location)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onRespawn(event: PlayerRespawnEvent) {
        players[event.player.uniqueId]?.seenAt(event.respawnLocation)
    }

    // locate only on the player's own thread, where reading their location is safe: the join event's.
    private fun track(player: Player, locate: Boolean): PaperChatPlayer {
        val chatter = PaperChatPlayer(player, players)
        if (locate) chatter.seenAt(player.location)
        players.compute(chatter.id) { id, previous ->
            if (previous != null) engine.playerLeft(id)
            chatter
        }
        engine.playerJoined(chatter)
        loaders.forEach { load(chatter, it) }
        return chatter
    }

    private fun load(chatter: PaperChatPlayer, loader: suspend (UUID) -> Map<String, Any?>) {
        if (scope.isClosed) return
        scope.launch(scope.execution.dispatcher(ExecutionContext.Async)) {
            val loaded = loader(chatter.id)
            // Publication, replacement and quit serialize on the same player key.
            players.computeIfPresent(chatter.id) { id, current ->
                if (current === chatter) engine.values.put(id, loaded)
                current
            }
        }
    }

    // A cue can arrive after the plugin disabled, when the hop is refused; there is nothing left to play.
    private fun onPlayer(player: Player, action: () -> Unit) {
        tasks.onEntity(player, action = action)
    }
}
