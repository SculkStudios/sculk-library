package studio.sculk.scene.packets

import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.packet.Packets
import studio.sculk.packet.packets
import studio.sculk.paper.PaperRuntime
import studio.sculk.scene.ViewerText
import studio.sculk.scene.ViewerTexts
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Per-viewer text for everyone on one shared text display, through whichever packet backend the
 * server runs. Hand it to `Scenes(runtime, placeholders, text, texts)`: a per-viewer
 * text node shown to everyone is then one entity, and each client the server sends it to gets its
 * own rendering in place of the entity's text, rewritten in the metadata packets the server sends and
 * updated with packets of its own when a placeholder changes. Other plugins' guards of entity metadata
 * see each viewer's text.
 *
 * A viewer's text renders on their own thread, never on a network thread, so a slow or world-reading
 * placeholder stalls no connection: until it has rendered, a client that starts tracking the display
 * sees the entity's own text, and then gets theirs in a packet of its own.
 *
 * Thread-safe, and safe on Folia and Canvas outside any region: it reads only its own concurrent state
 * and the viewer's current world, since another world may hold an entity with the same id. Everything
 * ends when the scope closes.
 */
@SculkExperimental
public class PacketSceneTexts private constructor(
    packets: Packets,
    scope: ResourceScope,
    worldOf: ((UUID) -> UUID?)?,
    onViewer: ViewerRunner,
    log: Logger?,
) : ViewerTexts {
    private val failures = AtomicLong()
    private val engine = TextEngine(packets, worldOf, onViewer) { failure -> reportFailure(log, failure) }

    init {
        scope.onClose { engine.close() }
    }

    /** Texts for [runtime]'s scenes, which learn of players leaving from the server. */
    public constructor(runtime: PaperRuntime, packets: Packets, scope: ResourceScope) :
        this(packets, scope, { viewer ->
            Bukkit.getPlayer(viewer)?.world?.uid
        }, { viewer, never, work -> onPlayer(runtime, viewer, never, work) }, runtime.plugin.logger) {
        val listener = Departures(engine)
        runtime.plugin.server.pluginManager.registerEvents(listener, runtime.plugin)
        scope.onClose { HandlerList.unregisterAll(listener) }
    }

    /**
     * Texts with no server, for tests over `FakePackets`: report departures with [left]. Without a
     * server it cannot tell two worlds' displays with one id apart, and draws neither. Texts render at
     * once on the thread that asks for them.
     */
    public constructor(packets: Packets, scope: ResourceScope) : this(packets, scope, null, { _, _, work -> work() }, null)

    /**
     * Texts with no server whose renders [onViewer] runs, standing in for each viewer's own thread: it
     * runs the work it is given for a viewer then or later, or never once they left.
     */
    public constructor(packets: Packets, scope: ResourceScope, onViewer: (viewer: UUID, work: () -> Unit) -> Unit) :
        this(packets, scope, null, { viewer, _, work -> onViewer(viewer, work) }, null)

    override fun attach(world: UUID, entityId: Int, render: (UUID) -> Component): ViewerText = engine.attach(world, entityId, render)

    /** [viewer] went offline; their client forgot every entity. */
    public fun left(viewer: UUID) {
        engine.left(viewer)
    }

    @SculkExperimental
    public companion object {
        private const val FAILURE_REPORT_EVERY = 100L

        // The viewer's entity scheduler runs on their region on Folia and Canvas and on the main thread on Paper.
        // Refused only while the plugin disables and its scope closes: the text is never needed then.
        private fun onPlayer(runtime: PaperRuntime, viewer: UUID, never: () -> Unit, work: () -> Unit) {
            val player = Bukkit.getPlayer(viewer) ?: return never()
            val ran = AtomicBoolean()
            runtime.ownerTasks.onEntity(player, settled = { if (!ran.get()) never() }) {
                ran.set(true)
                work()
            }
        }
    }

    private fun reportFailure(log: Logger?, failure: RuntimeException) {
        val count = failures.incrementAndGet()
        // A broken placeholder fails for every viewer: the first failure carries the trace, later ones a count.
        when {
            log == null -> {}
            count == 1L -> log.log(Level.WARNING, "A per-viewer scene text failed to render; its viewer sees the shared text.", failure)
            count % FAILURE_REPORT_EVERY == 0L -> log.warning("Per-viewer scene texts failed to render $count times; last: $failure")
        }
    }

    private class Departures(private val engine: TextEngine) : Listener {
        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            engine.left(event.player.uniqueId)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onWorldChange(event: PlayerChangedWorldEvent) {
            engine.leftWorld(event.player.uniqueId, event.from.uid)
        }

        // A respawn gives the client a new level, also in the world they died in; each display it gets there pairs again.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onRespawn(event: PlayerRespawnEvent) {
            engine.left(event.player.uniqueId)
        }
    }
}

/**
 * Per-viewer scene texts over the runtime's one [Packets] engine, ending with [runtime]. Without one,
 * an [UnsupportedCapability][SculkFailure.UnsupportedCapability] that says to show per-viewer text to
 * chosen players instead, which needs no backend.
 */
@SculkExperimental
public fun packetSceneTexts(runtime: PaperRuntime): SculkResult<PacketSceneTexts> = when (val found = packets(runtime)) {
    is SculkResult.Success -> SculkResult.success(PacketSceneTexts(runtime, found.value, runtime.scope.resources))

    is SculkFailure -> SculkFailure.UnsupportedCapability(
        "Per-viewer scene text for everyone",
        "no packet backend: ${(found as? SculkFailure.UnsupportedCapability)?.reason ?: found.message}",
        hint = "Show per-viewer text with Visibility.only, one entity per chosen viewer, or install PacketEvents " +
            "and add sculk-packets-packetevents.",
    )
}
