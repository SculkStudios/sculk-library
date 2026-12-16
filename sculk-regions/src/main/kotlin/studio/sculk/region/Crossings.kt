package studio.sculk.region

import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerMoveEvent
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
import kotlin.math.floor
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
    private class State(@Volatile var world: WorldKey, @Volatile var regions: RegionSet) {
        var generation = 0L
    }

    private class Destination(val world: WorldKey, val x: Double, val y: Double, val z: Double) {
        fun isSameBlock(other: Destination): Boolean =
            world == other.world && floor(x) == floor(other.x) && floor(y) == floor(other.y) && floor(z) == floor(other.z)
    }

    /** A move the server may still drop, and what it changes for a player in [before]. */
    private class Proposal(
        val to: Destination,
        val cause: CrossingCause,
        val generation: Long,
        val revision: Any,
        val before: RegionSet,
        val after: RegionSet,
        var crossings: List<RegionCrossing>,
    ) {
        var allowed: Boolean? = null
    }

    private val players = ConcurrentHashMap<UUID, State>()
    private val proposals = ConcurrentHashMap<PlayerMoveEvent, Proposal>()

    fun regions(player: UUID): RegionSet = players[player]?.regions ?: RegionSet.EMPTY

    fun world(player: UUID): WorldKey? = players[player]?.world

    /**
     * Moves [player] to [x], [y], [z] of [world] for [cause], firing what it crosses: leaving first, in
     * the order the player was in them, then entering. Returns false, changing nothing, when a handler
     * refused a crossing. On [CrossingCause.QUIT] the player leaves everything and is forgotten.
     */
    fun update(player: Player, world: WorldKey, x: Double, y: Double, z: Double, cause: CrossingCause, onCommit: () -> Unit = {}): Boolean {
        val proposal = proposal(player, Destination(world, x, y, z), cause)
        return decide(proposal) && finish(player, proposal, onCommit)
    }

    /**
     * Asks the handlers about a move that other plugins can still refuse or redirect; false when one
     * refused it. The player's regions change, and observers hear of it, only with [settle].
     */
    fun propose(event: PlayerMoveEvent, world: WorldKey, x: Double, y: Double, z: Double, cause: CrossingCause): Boolean {
        val proposal = proposal(event.player, Destination(world, x, y, z), cause)
        proposals[event] = proposal
        // Even a cancelled walk can be reinstated after HIGHEST or superseded by a nested teleport.
        return event.isCancelled || decide(proposal).also { proposal.allowed = it }
    }

    /** Returns false only when a crossing refuses the final destination. */
    fun settle(event: PlayerMoveEvent, world: WorldKey, x: Double, y: Double, z: Double, cause: CrossingCause): Boolean {
        val player = event.player
        val proposed = proposals.remove(event) ?: return update(player, world, x, y, z, cause)
        val to = Destination(world, x, y, z)
        if (!proposed.to.isSameBlock(to)) {
            return cause == CrossingCause.MOVE || update(player, world, x, y, z, cause)
        }
        return when (proposed.allowed) {
            true -> finish(player, proposed)

            false -> false

            null -> {
                val superseded = cause == CrossingCause.MOVE && proposed.generation != (players[player.uniqueId]?.generation ?: 0L)
                superseded || update(player, world, x, y, z, cause)
            }
        }
    }

    /** Cancelling a nested event leaves the enclosing event's decision intact. */
    fun withdraw(event: PlayerMoveEvent) {
        proposals.remove(event)
    }

    fun clear() {
        players.clear()
        proposals.clear()
    }

    private fun proposal(player: Player, to: Destination, cause: CrossingCause): Proposal {
        val state = players[player.uniqueId]
        val before = state?.regions ?: RegionSet.EMPTY
        val revision = index.revision
        val after = if (cause == CrossingCause.QUIT) RegionSet.EMPTY else index.at(to.world, to.x, to.y, to.z)
        return Proposal(to, cause, state?.generation ?: 0L, revision, before, after, crossings(player, to, cause, before, after))
    }

    private fun finish(player: Player, proposed: Proposal, onCommit: () -> Unit = {}): Boolean {
        var move = proposed
        // A new decision may itself change the index or move the player.
        while (true) {
            val state = players[player.uniqueId]
            val superseded = move.generation != (state?.generation ?: 0L)
            if (superseded && move.cause == CrossingCause.MOVE) return true
            if (!superseded && move.revision === index.revision && move.before === (state?.regions ?: RegionSet.EMPTY)) break
            val previous = move.crossings.associateBy { it.region.name }
            move = proposal(player, move.to, move.cause)
            move.crossings = move.crossings.map { crossing ->
                val earlier = previous[crossing.region.name]
                if (earlier != null && earlier::class == crossing::class && earlier.region == crossing.region) {
                    earlier
                } else {
                    events.decide(crossing)
                    if (crossing.isCancelled) return false
                    crossing
                }
            }
        }
        commit(player, move)
        onCommit()
        move.crossings.forEach(events::observe)
        return true
    }

    private fun crossings(
        player: Player,
        to: Destination,
        cause: CrossingCause,
        before: RegionSet,
        after: RegionSet,
    ): List<RegionCrossing> {
        if (before.hasSameNames(after)) return emptyList()
        val crossings = ArrayList<RegionCrossing>()
        val staying = after.nameCheck()
        val known = before.nameCheck()
        before.forEach { if (!staying(it.name)) crossings += RegionLeft(player, it, cause, to.world, to.x, to.y, to.z) }
        after.forEach { if (!known(it.name)) crossings += RegionEntered(player, it, cause, to.world, to.x, to.y, to.z) }
        return crossings
    }

    private fun RegionSet.hasSameNames(other: RegionSet): Boolean = size == other.size && indices.all { this[it].name == other[it].name }

    // Region priorities can change between snapshots, so matching names need not be in the same order.
    private fun RegionSet.nameCheck(): (String) -> Boolean {
        if (size <= 1) return { name -> name in this }
        val names = mapTo(HashSet()) { it.name }
        return { name -> name in names }
    }

    private fun decide(proposal: Proposal): Boolean = proposal.crossings.all { crossing ->
        events.decide(crossing)
        !crossing.isCancelled
    }

    private fun commit(player: Player, move: Proposal) {
        val id = player.uniqueId
        if (move.cause == CrossingCause.QUIT) {
            players.remove(id)
        } else {
            val state = players.getOrPut(id) { State(move.to.world, move.after) }
            state.world = move.to.world
            state.regions = move.after
            if (move.cause != CrossingCause.REGIONS_CHANGED) state.generation++
        }
    }
}
