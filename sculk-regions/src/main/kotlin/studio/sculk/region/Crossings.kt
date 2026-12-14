package studio.sculk.region

import org.bukkit.entity.Player
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.event.Cancellable
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass

/** Why a player entered or left a region. Only a move or a teleport can be refused; the rest have already happened. */
@SculkExperimental
public enum class CrossingCause(public val isCancellable: Boolean) {
    /** Walking, flying or falling into another block; refusing it puts the player back where they were. */
    MOVE(true),

    /** A teleport, a portal or another world's spawn; refusing it cancels the teleport. */
    TELEPORT(true),

    /** Riding a vehicle into another block. A vehicle's move cannot be undone, so it cannot be refused. */
    VEHICLE(false),

    /** Joining the server, or being online when the plugin started following players. */
    JOIN(false),

    /** Respawning after death. */
    RESPAWN(false),

    /** Arriving in another world without a teleport the plugin saw. */
    WORLD_CHANGE(false),

    /** Leaving the server: the player leaves every region they were in. */
    QUIT(false),

    /** The index changed around a player who stood still: a region was added, moved or removed. */
    REGIONS_CHANGED(false),
}

/**
 * A player crossing a region's boundary: [RegionEntered] or [RegionLeft], fired through [Regions.events].
 * [world], [x], [y], [z] are where the player is going. Valid only inside the handler, which runs on
 * the player's own thread.
 *
 * Setting [isCancelled] refuses the crossing, which only a [CrossingCause.isCancellable] cause
 * allows; for any other cause it throws [IllegalStateException]. A refused crossing refuses the whole
 * move: the player stays where they were and in the regions they were in, and the move's later
 * crossings are not fired.
 */
@SculkExperimental
public sealed class RegionCrossing(
    public val player: Player,
    public val region: Region,
    public val cause: CrossingCause,
    public val world: WorldKey,
    public val x: Double,
    public val y: Double,
    public val z: Double,
) : Cancellable {
    final override var isCancelled: Boolean = false
        set(value) {
            check(!value || cause.isCancellable) { "A crossing caused by $cause has already happened and cannot be refused." }
            field = value
        }
}

/** [player] entering [region]. */
@SculkExperimental
public class RegionEntered internal constructor(
    player: Player,
    region: Region,
    cause: CrossingCause,
    world: WorldKey,
    x: Double,
    y: Double,
    z: Double,
) : RegionCrossing(player, region, cause, world, x, y, z) {
    override fun toString(): String = "RegionEntered(${player.name} into ${region.name}, $cause)"
}

/** [player] leaving [region]. */
@SculkExperimental
public class RegionLeft internal constructor(
    player: Player,
    region: Region,
    cause: CrossingCause,
    world: WorldKey,
    x: Double,
    y: Double,
    z: Double,
) : RegionCrossing(player, region, cause, world, x, y, z) {
    override fun toString(): String = "RegionLeft(${player.name} out of ${region.name}, $cause)"
}

/**
 * The [RegionCrossing] handlers of one [Regions]. Listen handlers run when [decide] is called, on
 * the player's thread; observers are handed to [start] once the crossing is final. Thread-safe.
 */
internal class CrossingEvents(
    override val scope: SculkScope,
    private val start: (RegionCrossing, suspend () -> Unit) -> Unit,
    private val onFailure: (KClass<*>, Throwable) -> Unit,
) : SculkEvents {
    private class Handler(
        val type: KClass<*>,
        val priority: EventPriority,
        val includeCancelled: Boolean,
        val order: Long,
        val immediate: ((Any) -> Unit)?,
        val observer: (suspend (Any) -> Unit)?,
    )

    // Replaced whole on every change and kept sorted, so firing reads one array and takes no lock.
    @Volatile
    private var handlers: List<Handler> = emptyList()
    private val lock = Any()
    private val sequence = AtomicLong()

    override fun <E : Any> listen(type: KClass<E>, priority: EventPriority, includeCancelled: Boolean, handler: (E) -> Unit): SculkHandle {
        requireCrossing(type)
        // decide passes a handler only events its type accepts.
        @Suppress("UNCHECKED_CAST")
        return add(Handler(type, priority, includeCancelled, sequence.getAndIncrement(), handler as (Any) -> Unit, null))
    }

    override fun <E : Any> observe(type: KClass<E>, includeCancelled: Boolean, handler: suspend (E) -> Unit): SculkHandle {
        requireCrossing(type)
        // observe passes a handler only events its type accepts.
        @Suppress("UNCHECKED_CAST")
        return add(
            Handler(type, EventPriority.MONITOR, includeCancelled, sequence.getAndIncrement(), null, handler as suspend (Any) -> Unit),
        )
    }

    override fun handlers(): List<HandlerSnapshot> = handlers.map { handler ->
        HandlerSnapshot(
            handler.type.qualifiedName ?: handler.type.toString(),
            if (handler.observer != null) "observe" else "listen",
            handler.priority.name,
            null,
        )
    }

    /** Runs the listen handlers for [event] in priority order; they may cancel it. */
    fun decide(event: RegionCrossing) {
        for (handler in handlers) {
            val run = handler.immediate ?: continue
            if (!handler.type.isInstance(event) || (event.isCancelled && !handler.includeCancelled)) continue
            report(handler.type) { run(event) }
        }
    }

    /** Starts the observers of [event], which has happened. */
    fun observe(event: RegionCrossing) {
        for (handler in handlers) {
            val run = handler.observer ?: continue
            if (!handler.type.isInstance(event)) continue
            start(event) { report(handler.type) { run(event) } }
        }
    }

    private fun add(handler: Handler): SculkHandle {
        synchronized(lock) { handlers = (handlers + handler).sortedWith(compareBy(Handler::priority, Handler::order)) }
        return scope.resources.ownedHandle { synchronized(lock) { handlers = handlers - handler } }
    }

    private inline fun report(type: KClass<*>, action: () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            onFailure(type, failure)
        }
    }

    private fun requireCrossing(type: KClass<*>) {
        require(type.java.isAssignableFrom(RegionCrossing::class.java) || RegionCrossing::class.java.isAssignableFrom(type.java)) {
            "Regions fire only RegionEntered and RegionLeft, never ${type.qualifiedName}; listen to other events through the runtime."
        }
    }
}

/**
 * Which regions each player is in, and the crossings each update fires. A player's state changes only
 * on that player's thread, where the platform delivers their events; any thread may read it.
 */
internal class CrossingTracker(private val index: RegionIndex, private val events: CrossingEvents) {
    private class State(@Volatile var world: WorldKey, @Volatile var regions: RegionSet)

    private val players = ConcurrentHashMap<UUID, State>()

    fun regions(player: UUID): RegionSet = players[player]?.regions ?: RegionSet.EMPTY

    fun world(player: UUID): WorldKey? = players[player]?.world

    /**
     * Moves [player] to [x], [y], [z] of [world] for [cause], firing what it crosses: leaving first, in
     * the order the player was in them, then entering. Returns false, changing nothing, when a handler
     * refused a crossing. On [CrossingCause.QUIT] the player leaves everything and is forgotten.
     */
    fun update(player: Player, world: WorldKey, x: Double, y: Double, z: Double, cause: CrossingCause): Boolean {
        val id = player.uniqueId
        val state = players[id]
        val before = state?.regions ?: RegionSet.EMPTY
        val after = if (cause == CrossingCause.QUIT) RegionSet.EMPTY else index.at(world, x, y, z)
        val crossings = ArrayList<RegionCrossing>(0)
        before.forEach { if (!after.contains(it.name)) crossings += RegionLeft(player, it, cause, world, x, y, z) }
        after.forEach { if (!before.contains(it.name)) crossings += RegionEntered(player, it, cause, world, x, y, z) }
        for (crossing in crossings) {
            events.decide(crossing)
            if (crossing.isCancelled) return false
        }
        when {
            cause == CrossingCause.QUIT -> players.remove(id)

            state == null -> players[id] = State(world, after)

            else -> {
                state.world = world
                state.regions = after
            }
        }
        crossings.forEach(events::observe)
        return true
    }

    fun clear(): Unit = players.clear()
}
