package studio.sculk.scene

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityRemoveEvent
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.failureOrNull
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.ref
import studio.sculk.placeholder.PlaceholderChange
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.text.Text
import studio.sculk.time.ClickLimiter
import studio.sculk.time.SculkClock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** One interaction and kind of click, which a player's cooldown counts on its own. */
internal data class SceneClickKey(val entity: UUID, val action: SceneClick.Action)

// One tick: both halves of one right click arrive within it.
private val ONE_TICK = 50.milliseconds

/** The interval a click [cooldown] is held to: never under one tick. */
internal fun clickInterval(cooldown: Duration): Duration = maxOf(cooldown, ONE_TICK)

/** A chunk of one world, for scenes waiting for it to load. */
internal data class ChunkKey(val world: UUID, val x: Int, val z: Int)

/**
 * The Paper implementation of [Scenes]: owns the listener every scene shares and routes server
 * events and placeholder changes to the scenes they concern. Thread-safe; listeners run on
 * whichever region fires the event.
 */
internal class PaperScenes(
    val plugin: Plugin,
    private val tasks: OwnerTasks,
    parent: SculkScope,
    val placeholders: PlaceholderRegistry?,
    val text: Text,
    val texts: ViewerTexts?,
    clock: SculkClock,
) : Scenes {
    val scope: SculkScope = parent.child("scenes")
    private val scenes = ConcurrentHashMap.newKeySet<PaperScene>()
    private val pending = ConcurrentHashMap.newKeySet<Entity>()
    private val owners = ConcurrentHashMap<UUID, PaperScene>()
    private val waiting = ConcurrentHashMap<ChunkKey, MutableSet<PaperScene>>()

    // Kept from join and quit events rather than asked of the server, whose player maps are not
    // meant to be read from region and async threads.
    private val online = ConcurrentHashMap<UUID, Player>()
    private val worldWatchers = CopyOnWriteArrayList<WorldWatcher>()
    private val listener = SceneListener()
    private val counter = AtomicLong()

    private val clicks = ClickLimiter<SceneClickKey>(clock)

    /**
     * Whether [player]'s [action] on interaction [entity] reaches its handler: per player, interaction and
     * action at most one per [cooldown], whichever hand made it, so alternating hands or an auto-clicker
     * cannot run a handler faster. One tick at least, which also counts the two events of one right click once.
     */
    fun admitsClick(player: UUID, entity: UUID, action: SceneClick.Action, cooldown: Duration): Boolean =
        clicks.admits(player, SceneClickKey(entity, action), clickInterval(cooldown))

    init {
        plugin.server.pluginManager.registerEvents(listener, plugin)
        plugin.server.onlinePlayers.forEach { online[it.uniqueId] = it }
        scope.resources.onClose { HandlerList.unregisterAll(listener) }
        scope.resources.onClose {
            // A tracked task still pending at disable will be retired without running its body.
            for (entity in pending) {
                cleanup("remove a pending scene entity") {
                    if (scope.execution.executor.owns(ExecutionContext.Entity(entity.ref))) removePending(entity)
                }
            }
        }
        placeholders?.onChange(::route)?.let { scope.resources.own(it) }
    }

    override val open: Collection<Scene> get() = scenes.toCollection(ArrayList())

    override fun spawn(spec: SceneSpec, anchor: Anchor, visibility: Visibility): SculkResult<Scene> = create(spec, anchor, visibility, null)

    override fun spawn(spec: SceneSpec, anchor: Anchor, visibility: Visibility, scope: SculkScope): SculkResult<Scene> {
        check(!scope.isClosed) { "Cannot spawn a scene into closed scope '${scope.name}'." }
        return create(spec, anchor, visibility, scope)
    }

    private fun create(spec: SceneSpec, anchor: Anchor, visibility: Visibility, owner: SculkScope?): SculkResult<Scene> {
        val viewers = Viewers.of(visibility)
        SceneRules.check(spec, viewers, texts != null).failureOrNull()?.let { return it }
        val scene = PaperScene(this, spec, anchor, viewers, counter.incrementAndGet())
        scenes += scene
        scene.start()
        // Released when the scene ends first, so scenes spawned and ended by the thousand never pile up in a long-lived owner.
        if (owner != null) scene.onEnd(owner.resources.ownedHandle(scene::close)::close)
        return SculkResult.success(scene)
    }

    fun remove(entity: Entity) {
        if (!pending.add(entity)) return
        try {
            tasks.onEntity(entity, settled = { pending.remove(entity) }) { removePending(entity) }
        } catch (failure: Throwable) {
            pending.remove(entity)
            throw failure
        }
    }

    private fun removePending(entity: Entity) {
        if (pending.remove(entity)) entity.remove()
    }

    inline fun cleanup(step: String, action: () -> Unit) {
        try {
            action()
        } catch (failure: Throwable) {
            plugin.logger.log(Level.WARNING, "Could not $step.", failure)
        }
    }

    /** Tells [watcher] of every world loading and unloading until the handle closes. */
    fun follow(watcher: WorldWatcher): SculkHandle {
        worldWatchers += watcher
        return SculkHandle { worldWatchers -= watcher }
    }

    fun player(id: UUID): Player? = online[id]

    fun own(entity: UUID, scene: PaperScene) {
        owners[entity] = scene
    }

    fun disown(entity: UUID) {
        owners.remove(entity)
    }

    fun await(chunk: ChunkKey, scene: PaperScene) {
        waiting.compute(chunk) { _, waiters -> (waiters ?: ConcurrentHashMap.newKeySet()).apply { add(scene) } }
    }

    fun stopAwaiting(chunk: ChunkKey, scene: PaperScene) {
        waiting.computeIfPresent(chunk) { _, waiters -> waiters.apply { remove(scene) }.takeIf { it.isNotEmpty() } }
    }

    fun ended(scene: PaperScene) {
        scenes -= scene
        waiting.keys.forEach { stopAwaiting(it, scene) }
    }

    private fun clicked(player: Player, entity: UUID, action: SceneClick.Action, hand: EquipmentSlot?) {
        val scene = owners[entity] ?: return
        scene.clicked(entity, player, action, hand)
    }

    private fun route(change: PlaceholderChange) {
        val tag = change.key.tag
        scenes.forEach { it.signal(change, tag) }
    }

    private inner class SceneListener : Listener {
        // Fires for every removal, unloads included, on the thread that removes the entity.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onRemove(event: EntityRemoveEvent) {
            val id = event.entity.uniqueId
            owners.remove(id)?.removed(id)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onChunkLoad(event: ChunkLoadEvent) {
            val chunk = ChunkKey(event.world.uid, event.chunk.x, event.chunk.z)
            waiting[chunk]?.forEach { it.chunkLoaded(chunk) }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onWorldLoad(event: WorldLoadEvent) {
            worldWatchers.forEach { it.loaded(event.world.name) }
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        fun onWorldUnload(event: WorldUnloadEvent) {
            worldWatchers.forEach { it.unloading(event.world.name) }
        }

        // Each half of a right click fires its own event, on the clicking player's thread.
        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        fun onUseAt(event: PlayerInteractAtEntityEvent) {
            clicked(event.player, event.rightClicked.uniqueId, SceneClick.Action.INTERACT, event.hand)
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        fun onUse(event: PlayerInteractEntityEvent) {
            clicked(event.player, event.rightClicked.uniqueId, SceneClick.Action.INTERACT, event.hand)
        }

        // The only event a hit on an interaction fires; Paper fires it already cancelled, as nothing will be damaged.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onHit(event: PrePlayerAttackEntityEvent) {
            clicked(event.player, event.attacked.uniqueId, SceneClick.Action.ATTACK, null)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onJoin(event: PlayerJoinEvent) {
            online[event.player.uniqueId] = event.player
            scenes.forEach { it.joined(event.player.uniqueId) }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            clicks.forget(event.player.uniqueId)
            online.remove(event.player.uniqueId)
            scenes.forEach { it.left(event.player.uniqueId) }
        }
    }
}
