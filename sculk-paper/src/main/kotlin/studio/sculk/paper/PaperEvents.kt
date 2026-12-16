@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.paper

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withContext
import org.bukkit.Bukkit
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockEvent
import org.bukkit.event.entity.EntityEvent
import org.bukkit.event.inventory.InventoryEvent
import org.bukkit.event.player.PlayerEvent
import org.bukkit.event.vehicle.VehicleEvent
import org.bukkit.plugin.EventExecutor
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.execution.CallSites
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass
import org.bukkit.event.EventPriority as BukkitPriority

/**
 * Paper events through Sculk's handler kinds. Registration uses the public
 * `PluginManager.registerEvent`; handlers end when the plugin scope begins to close.
 *
 * Register concrete event types, such as `PlayerJoinEvent`: Bukkit dispatches by the exact class
 * that owns a handler list and refuses abstract ones. On Folia and Canvas, events fire in parallel
 * across regions, so state shared between handlers must be thread-safe.
 */
internal class PaperEvents(private val runtime: PaperRuntime) : SculkEvents {
    @SculkExperimental
    override val scope: SculkScope get() = runtime.scope

    private val live = ConcurrentHashMap.newKeySet<HandlerSnapshot>()

    override fun handlers(): List<HandlerSnapshot> = ArrayList(live)

    override fun <E : Any> listen(type: KClass<E>, priority: EventPriority, includeCancelled: Boolean, handler: (E) -> Unit): SculkHandle =
        register(type, priority.bukkit, includeCancelled, "listen") { event -> handler(event) }

    /**
     * Observers run at MONITOR, when every decision is final. Each starts at once on the thread that
     * fired the event and resumes after a suspension in the event's own context: the player's or
     * entity's for their events, the block's region for block events, the global region otherwise.
     * An asynchronous event, such as chat, belongs to no game thread: its observer resumes in Async.
     */
    override fun <E : Any> observe(type: KClass<E>, includeCancelled: Boolean, handler: suspend (E) -> Unit): SculkHandle =
        register(type, BukkitPriority.MONITOR, includeCancelled, "observe") { event ->
            val scope = runtime.scope
            scope.launch(scope.execution.dispatcher(contextOf(event)), CoroutineStart.UNDISPATCHED) {
                report(type) { handler(event) }
            }
        }

    /**
     * Fires a Bukkit [event] where Paper accepts it: a synchronous one in its owner's context, which on Folia
     * and Canvas is the only tick thread allowed to touch what it names, and an asynchronous one on Async,
     * since every region thread counts as primary and Paper throws for an async event fired there.
     */
    override suspend fun call(event: Any): Boolean {
        require(event is Event) { "${event::class.simpleName} is not a Bukkit event; call fires Bukkit events on Paper." }
        val scope = runtime.scope
        withContext(scope.execution.dispatcher(contextOf(event))) { Bukkit.getPluginManager().callEvent(event) }
        return (event as? Cancellable)?.isCancelled != true
    }

    private fun <E : Any> register(
        type: KClass<E>,
        priority: BukkitPriority,
        includeCancelled: Boolean,
        kind: String,
        run: (E) -> Unit,
    ): SculkHandle {
        val eventType = bukkitType(type)
        val listener = object : Listener {}
        val executor = EventExecutor { _, event ->
            // Paper delivers until the handler is unregistered, which waits for the plugin's last saves.
            if (!type.isInstance(event) || runtime.scope.isClosed) return@EventExecutor
            if (!includeCancelled && (event as? Cancellable)?.isCancelled == true) return@EventExecutor
            // type.isInstance(event) was checked above.
            @Suppress("UNCHECKED_CAST")
            report(type) { run(event as E) }
        }
        val site = if (runtime.developmentMode) CallSites.caller() else null
        val snapshot = HandlerSnapshot(type.qualifiedName ?: eventType.name, kind, priority.name, site)
        Bukkit.getPluginManager().registerEvent(eventType, listener, priority, executor, runtime.plugin, false)
        live += snapshot
        return runtime.scope.resources.ownedHandle {
            live -= snapshot
            HandlerList.unregisterAll(listener)
        }
    }

    private fun bukkitType(type: KClass<*>): Class<out Event> {
        require(Event::class.java.isAssignableFrom(type.java)) { "${type.simpleName} is not a Bukkit event." }
        return type.java.asSubclass(Event::class.java)
    }

    private inline fun report(type: KClass<*>, action: () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            // A closing scope or a player who left cancels an observer; that is not a failure.
            throw cancelled
        } catch (failure: Exception) {
            runtime.log.error("A ${type.simpleName} handler in ${runtime.name} failed.", failure)
        }
    }

    private fun contextOf(event: Any): ExecutionContext = when {
        (event as? Event)?.isAsynchronous == true -> ExecutionContext.Async
        else -> ownerOf(event)
    }

    private fun ownerOf(event: Any): ExecutionContext = when (event) {
        is PlayerEvent -> ExecutionContext.Entity(event.player.ref)
        is EntityEvent -> ExecutionContext.Entity(event.entity.ref)
        is VehicleEvent -> ExecutionContext.Entity(event.vehicle.ref)
        is InventoryEvent -> ExecutionContext.Entity(event.view.player.ref)
        is BlockEvent -> event.block.let { ExecutionContext.Region.ofBlock(WorldKey(it.world.key.asString()), it.x, it.z) }
        else -> ExecutionContext.Global
    }
}

private val EventPriority.bukkit: BukkitPriority
    get() = when (this) {
        EventPriority.LOWEST -> BukkitPriority.LOWEST
        EventPriority.LOW -> BukkitPriority.LOW
        EventPriority.NORMAL -> BukkitPriority.NORMAL
        EventPriority.HIGH -> BukkitPriority.HIGH
        EventPriority.HIGHEST -> BukkitPriority.HIGHEST
        EventPriority.MONITOR -> BukkitPriority.MONITOR
    }
