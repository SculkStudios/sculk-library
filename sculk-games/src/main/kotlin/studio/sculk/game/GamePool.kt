package studio.sculk.game

import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/** How many games a [GamePool] runs. */
@SculkExperimental
public data class PoolSettings(
    /** The most games running at once, further limited by the venues' capacity. */
    public val maxGames: Int = 4,
    /** How many games to keep open and taking joins even with nobody waiting, so a join never waits for a venue. */
    public val idleGames: Int = 0,
) {
    init {
        require(maxGames >= 1) { "A pool runs at least one game, but maxGames was $maxGames." }
        require(idleGames in 0..maxGames) { "idleGames is between 0 and maxGames ($maxGames), but was $idleGames." }
    }
}

/** Where [GamePool.enqueue] put a member. */
@SculkExperimental
public sealed class QueueTicket<S : Any> {
    /** In [game] at once, as [participant]. */
    @SculkExperimental
    public class Placed<S : Any>(public val game: Game<S>, public val participant: GameParticipant) : QueueTicket<S>() {
        override fun toString(): String = "Placed(${participant.name} in ${game.name})"
    }

    /** Waiting at [position], 1 for the next to be placed, until a game has room. */
    @SculkExperimental
    public class Waiting<S : Any>(public val position: Int) : QueueTicket<S>() {
        override fun toString(): String = "Waiting($position)"
    }
}

/**
 * Up to [capacity] concurrent games of one [spec], each at its own venue, and a queue that places
 * members into the next game with room: matchmaking for a lobby. A game opens when members wait and
 * no game takes them, or to keep [PoolSettings.idleGames] open; it gets a venue first, which may take
 * a while, such as copying a template world. An ended game gives its venue back and leaves the pool.
 *
 * Members are placed into the fullest game that takes joins, so games fill and start rather than
 * splitting players between them; waiting members are placed first come, first served. Placing
 * waiting members and opening games run on the pool's coroutines in the global context, so a member
 * queued while every game was full is placed on a later tick.
 *
 * Thread-safe. Closing the pool, or its scope, ends its games and empties the queue; venues of games
 * that end while the plugin itself is closing are not given back, as nothing can run any more.
 */
@SculkExperimental
public class GamePool<S : Any> internal constructor(
    private val service: Games,
    public val spec: GameSpec<S>,
    private val venues: GameVenues,
    public val settings: PoolSettings,
    private val parent: SculkScope,
) : SculkHandle {
    /** Owns the pool's coroutines; closing it closes the pool. */
    public val scope: SculkScope = parent.child("pool/${spec.id}")

    private val lock = Any()
    private val instances = mutableListOf<Game<S>>()
    private val queue = LinkedHashMap<UUID, GameMember>()
    private var opening = 0
    private val reconcileQueued = AtomicBoolean()

    @Volatile private var closed = false

    /** The most games that run at once: [PoolSettings.maxGames], or fewer when the venues have fewer. */
    public val capacity: Int get() = minOf(settings.maxGames, venues.capacity)

    /** The games running now, oldest first. */
    public val games: List<Game<S>> get() = synchronized(lock) { instances.filter { !it.isEnded } }

    /** The members waiting, next to be placed first. */
    public val waiting: List<GameMember> get() = synchronized(lock) { queue.values.toList() }

    /** Why the last attempt to open a game failed, or null when none has. */
    @Volatile
    public var lastFailure: SculkFailure? = null
        private set

    /** [member]'s place in the queue, 1 for the next, or null when they are not waiting. */
    public fun positionOf(member: UUID): Int? = synchronized(lock) { queue.keys.indexOf(member).takeIf { it >= 0 }?.plus(1) }

    /**
     * Places [member] in the fullest game that takes joins, or queues them until one does, opening a
     * game when capacity allows. A member already waiting keeps their place. Refused with
     * [GameRefused] when they are in a game already ([GameRefused.Reason.ALREADY_JOINED]), the spec's
     * permission or admit rule turns them away ([GameRefused.Reason.NOT_PERMITTED]), or the pool is
     * closed ([GameRefused.Reason.CLOSED]).
     */
    public fun enqueue(member: GameMember): SculkResult<QueueTicket<S>> = synchronized(lock) {
        val position = queue.keys.indexOf(member.id)
        when {
            closed -> GameRefused(spec.id, member.name, GameRefused.Reason.CLOSED)

            position >= 0 -> SculkResult.success(QueueTicket.Waiting<S>(position + 1))

            service.gameOf(member.id) != null -> GameRefused(spec.id, member.name, GameRefused.Reason.ALREADY_JOINED)

            else -> admissionRules(spec, spec.id, member) ?: place(member)?.let { (game, participant) ->
                SculkResult.success(QueueTicket.Placed(game, participant))
            } ?: run {
                queue[member.id] = member
                grow()
                SculkResult.success(QueueTicket.Waiting<S>(queue.size))
            }
        }
    }

    /** Takes [member] out of the queue; false when they were not waiting. A member placed in a game leaves it with `Game.leave`. */
    public fun dequeue(member: UUID): Boolean = synchronized(lock) { queue.remove(member) != null }

    /** Closes the pool: its games end and its queue empties. Idempotent. */
    override fun close() {
        scope.close()
    }

    internal fun start() {
        scope.resources.onClosing(::shutdown)
        synchronized(lock) { grow() }
    }

    // Called with the pool's lock held; joining takes each game's lock after it, never the reverse.
    private fun place(member: GameMember): Pair<Game<S>, GameParticipant>? {
        val candidates = instances.filter { it.acceptsJoins }.sortedByDescending { it.players.size }
        for (game in candidates) {
            val joined = game.join(member)
            if (joined is SculkResult.Success) return game to joined.value
        }
        return null
    }

    private fun grow() {
        if (closed) return
        val withRoom = instances.count { it.acceptsJoins }
        val forQueue = if (queue.isEmpty()) 0 else ceilDiv(queue.size, spec.maxPlayers)
        var wanted = maxOf(settings.idleGames, forQueue) - withRoom - opening
        while (wanted > 0 && instances.count { !it.isEnded } + opening < capacity) {
            opening++
            wanted--
            if (!launch(scope) { open() }) opening--
        }
    }

    private suspend fun open() {
        val acquired = try {
            venues.acquire()
        } catch (cancelled: CancellationException) {
            synchronized(lock) { opening-- }
            throw cancelled
        } catch (failure: Exception) {
            SculkFailure.OperationFailed("prepare a venue for ${spec.id}", failure)
        }
        when (acquired) {
            is SculkFailure -> {
                synchronized(lock) { opening-- }
                lastFailure = acquired
                scope.failures.report(acquired)
            }

            is SculkResult.Success -> {
                val venue = acquired.value
                val game = synchronized(lock) {
                    opening--
                    if (closed) null else service.start(spec, venue, scope).also { started -> instances += started }
                }
                if (game == null) {
                    venues.release(venue)
                    return
                }
                game.whenChanged(::requestReconcile)
                game.whenEnded { ended(game, venue) }
                reconcile()
            }
        }
    }

    // Runs under the ending game's lock: it only launches, so the pool's lock is never taken inside a game's.
    private fun ended(game: Game<S>, venue: GameVenue) {
        val released = launch(if (scope.isClosed) parent else scope) {
            synchronized(lock) { instances.remove(game) }
            venues.release(venue)
            if (!scope.isClosed) reconcile()
        }
        if (!released) synchronized(lock) { instances.remove(game) }
    }

    private fun requestReconcile() {
        if (reconcileQueued.compareAndSet(false, true)) {
            val launched = launch(scope) {
                reconcileQueued.set(false)
                reconcile()
            }
            if (!launched) reconcileQueued.set(false)
        }
    }

    private fun reconcile() {
        synchronized(lock) {
            if (closed) return
            for (member in queue.values.toList()) {
                val gone = service.gameOf(member.id) != null || admissionRules(spec, spec.id, member) != null
                if (!gone && place(member) == null) break
                queue.remove(member.id)
            }
            grow()
        }
    }

    private fun shutdown() {
        val running = synchronized(lock) {
            closed = true
            queue.clear()
            instances.toList()
        }
        running.forEach(Game<S>::end)
    }

    private fun launch(scope: SculkScope, block: suspend () -> Unit): Boolean {
        if (scope.isClosed) return false
        return try {
            scope.launch { block() }
            true
        } catch (closing: IllegalStateException) {
            false
        }
    }

    override fun toString(): String = "GamePool(${spec.id}, ${games.size} of $capacity games, ${waiting.size} waiting)"

    private companion object {
        fun ceilDiv(a: Int, b: Int): Int = if (a == 0) 0 else (a - 1) / b + 1
    }
}
