package studio.sculk.effect

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import studio.sculk.paper.regionContext
import studio.sculk.runtime.PlatformInfo
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import kotlin.coroutines.CoroutineContext

/**
 * The Paper implementation of [Effects]: owns the listener and the viewer table every emitter, cue,
 * post effect and waypoint shares. Thread-safe; listeners run on the thread of the player concerned.
 */
internal class PaperEffects(
    runtime: PaperRuntime,
    parent: SculkScope,
    override val budget: VisualBudget,
    postEffectAdapter: () -> PostEffectAdapter?,
    waypointAdapter: () -> WaypointAdapter?,
) : Effects {
    val plugin: Plugin = runtime.plugin
    private val tasks = runtime.ownerTasks
    val scope: SculkScope = parent.child("effects")
    val ledger = BudgetLedger(budget, runtime.clock)
    private val running = ConcurrentHashMap.newKeySet<Emitter>()

    // Kept from join and quit events rather than asked of the server, whose player maps are not
    // meant to be read from region and async threads.
    private val online = ConcurrentHashMap<UUID, Player>()
    private val listener = EffectListener()
    private val fireworks = PaperFireworks(this)

    override val postEffects: PaperPostEffects = PaperPostEffects(this, postEffectAdapter)

    // Folia 26.3's waypoint manager tracks nothing (trackWaypoint is empty), so the API would do nothing there.
    private val locatorBarDisabled = runtime.platform.kind == PlatformInfo.Kind.FOLIA

    override val waypoints: PaperWaypoints =
        PaperWaypoints(this, { if (locatorBarDisabled) null else waypointAdapter() }, locatorBarDisabled)

    init {
        plugin.server.pluginManager.registerEvents(listener, plugin)
        plugin.server.onlinePlayers.forEach { online[it.uniqueId] = it }
        scope.resources.onClose(::shutDown)
    }

    override val emitters: Collection<Emitter> get() = running.toList()

    override fun emit(spec: EmitterSpec, origin: Origin, viewers: Viewers): Emitter {
        val emitter = PaperEmitter(this, spec, origin, viewers)
        running += emitter
        emitter.start { running -= emitter }
        return emitter
    }

    override fun play(cue: SoundCue, player: Player): Playback =
        PaperPlayback(this, cue, PaperPlayback.Target.ToPlayer(player)).also { it.start() }

    override fun play(cue: SoundCue, origin: Origin, viewers: Viewers): Playback =
        PaperPlayback(this, cue, PaperPlayback.Target.At(origin, viewers)).also { it.start() }

    override fun remainingBudget(player: Player): Long = ledger.remaining(player.uniqueId)

    override fun launch(spec: FireworkSpec, at: Location): EffectHandle = fireworks.start(spec, at, burst = false)

    override fun burst(spec: FireworkSpec, at: Location): EffectHandle = fireworks.start(spec, at, burst = true)

    fun player(id: UUID): Player? = online[id]

    /** The dispatcher of the thread owning [origin]. */
    fun dispatcherOf(origin: Origin): CoroutineContext = when (origin) {
        is Origin.At -> scope.execution.dispatcher(origin.location.regionContext())
        is Origin.Following -> scope.execution.dispatcher(ExecutionContext.Entity(origin.entity.ref))
    }

    /**
     * Where [origin] stands now, or null when nothing should play there this tick: its world is gone
     * or its chunk is not loaded. Called on the origin's owner, so the chunk check and the entity read
     * are safe.
     */
    fun locate(origin: Origin): Location? = when (origin) {
        is Origin.At -> origin.location.takeIf { it.isWorldLoaded && it.world?.isChunkLoaded(it.blockX shr 4, it.blockZ shr 4) == true }
        is Origin.Following -> origin.entity.location.add(origin.offset.x, origin.offset.y, origin.offset.z)
    }

    /**
     * The players [viewers] names who stand within [range] blocks of [at] and whose thread is this
     * one. On Folia and Canvas a player near a loaded place shares its region, so this reaches every
     * player in range there, and never touches a player another thread owns.
     */
    fun receivers(at: Location, range: Double, viewers: Viewers): List<Player> {
        val world = at.world ?: return emptyList()
        val candidates: Collection<Player> = when (viewers) {
            Viewers.Everyone -> at.getNearbyPlayers(range)
            is Viewers.Only -> viewers.ids.mapNotNull(online::get)
        }
        val limit = range * range
        return candidates.filter { player ->
            Bukkit.isOwnedByCurrentRegion(player) && player.world == world && player.location.distanceSquared(at) <= limit
        }
    }

    /**
     * Runs [work] on [entity]'s thread soon, unless the scope is closing; a closing scope has already
     * put everything back. Ignored when the entity is gone by then.
     */
    fun onEntity(entity: Entity, work: () -> Unit) {
        if (scope.isClosed) return
        try {
            scope.launch(scope.execution.dispatcher(ExecutionContext.Entity(entity.ref))) { work() }
        } catch (_: IllegalStateException) {
            // The scope closed in between; shutDown already ran.
        }
    }

    /** Runs [work] for [entity] while the scope closes, on its owner or here at shutdown (THREADING.md rule 8). */
    fun finallyOn(entity: Entity, work: () -> Unit) {
        try {
            tasks.onEntity(entity, action = work)
        } catch (failure: RuntimeException) {
            plugin.logger.log(Level.WARNING, "Sculk effects could not restore ${entity.uniqueId} while closing", failure)
        }
    }

    private fun shutDown() {
        HandlerList.unregisterAll(listener)
        running.clear()
        postEffects.closeAll()
        waypoints.closeAll()
        fireworks.closeAll()
    }

    private inner class EffectListener : Listener {
        @EventHandler(priority = EventPriority.MONITOR)
        fun onJoin(event: PlayerJoinEvent) {
            online[event.player.uniqueId] = event.player
        }

        // Runs on the leaving player's thread before Minecraft saves them, so nothing of ours is saved.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            val player = event.player
            online.remove(player.uniqueId)
            ledger.forget(player.uniqueId)
            postEffects.left(player)
            waypoints.left(player)
        }

        @EventHandler(priority = EventPriority.LOWEST)
        fun onDamage(event: EntityDamageByEntityEvent) {
            fireworks.onDamage(event)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onRemoved(event: EntityRemoveFromWorldEvent) {
            fireworks.onRemoved(event)
        }
    }
}
