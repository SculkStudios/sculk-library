package studio.sculk.game

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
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
 * waiting members, opening games and giving venues back run in the global context and never at once, so
 * a member who is queued is placed on a later tick.
 *
 * Thread-safe, and callable from a game's handlers. Closing the pool, or its scope, ends its games and
 * empties the queue; their venues are given back on the next tick, and one still being prepared as soon
 * as it is ready. [close] inside a handler of any game empties the queue and refuses members at once, and
 * ends the games when that handler's game is free again. Only when the scope the pool was opened in
 * closes, as when the plugin disables, are venues not given back, as nothing can run any more.
 */
@SculkExperimental
public class GamePool<S : Any> internal constructor(
    private val service: Games,
    public val spec: GameSpec<S>,
    private val venues: GameVenues,
    public val settings: PoolSettings,
    private val parent: SculkScope,
) : SculkHandle {
    /** Owns the pool's games; closing it closes the pool. */
    public val scope: SculkScope = parent.child("pool/${spec.id}")

    // Taken after a game's lock (see there): held only to read and change the pool's own fields, never while calling a
    // game, an admit rule or a venue provider.
    private val lock = Any()

    // The games whose venue is not given back yet, ended ones included.
    private val instances = mutableListOf<Game<S>>()
    private val queue = LinkedHashMap<UUID, Queued>()
    private var opening = 0
    private val reconcileQueued = AtomicBoolean()

    // One coroutine places waiting members at a time, so each is placed once and in order; suspends, never blocks.
    private val placing = Mutex()

    @Volatile private var closed = false

    // One stay in the queue, compared by identity: a member who left it and queued again is another one.
    private class Queued(val member: GameMember)

    /** The most games that run at once: [PoolSettings.maxGames], or fewer when the venues have fewer. */
    public val capacity: Int get() = minOf(settings.maxGames, venues.capacity)

    /** The games running now, oldest first. */
    public val games: List<Game<S>> get() = synchronized(lock) { instances.filter { !it.isEnded } }

    /** The members waiting, next to be placed first. */
    public val waiting: List<GameMember> get() = synchronized(lock) { queue.values.map { it.member } }

    /** Why the last attempt to open a game failed, or null when none has. */
    @Volatile
    public var lastFailure: SculkFailure? = null
        private set

    /** [member]'s place in the queue, 1 for the next, or null when they are not waiting. */
    public fun positionOf(member: UUID): Int? = synchronized(lock) { queue.keys.indexOf(member).takeIf { it >= 0 }?.plus(1) }

    /**
     * Places [member] in the fullest game that takes joins, or queues them until one does, opening a
     * game when capacity allows. They are queued as well while others wait, and when a game's handler
     * calls this, and are then placed on a later tick. A member already waiting keeps their place.
     * Refused with [GameRefused] when they are in a game already ([GameRefused.Reason.ALREADY_JOINED]),
     * the spec's permission or admit rule turns them away ([GameRefused.Reason.NOT_PERMITTED]), or the
     * pool is closed ([GameRefused.Reason.CLOSED]).
     */
    public fun enqueue(member: GameMember): SculkResult<QueueTicket<S>> {
        if (closed) return refused(member, GameRefused.Reason.CLOSED)
        positionOf(member.id)?.let { position -> return SculkResult.success(QueueTicket.Waiting(position)) }
        if (service.gameOf(member.id) != null) return refused(member, GameRefused.Reason.ALREADY_JOINED)
        admissionRules(spec, spec.id, member)?.let { return it }
        // A handler holds its game's lock; joining another game under it could deadlock with that game doing the same.
        if (synchronized(lock) { queue.isEmpty() } && !GameTurn.isInGame) {
            place(member)?.let { (game, participant) -> return SculkResult.success(QueueTicket.Placed(game, participant)) }
            if (service.gameOf(member.id) != null) return refused(member, GameRefused.Reason.ALREADY_JOINED)
        }
        val position = synchronized(lock) {
            if (closed) return refused(member, GameRefused.Reason.CLOSED)
            queue.putIfAbsent(member.id, Queued(member))
            queue.keys.indexOf(member.id) + 1
        }
        requestReconcile()
        return SculkResult.success(QueueTicket.Waiting(position))
    }

    /** Takes [member] out of the queue; false when they were not waiting. A member placed in a game leaves it with `Game.leave`. */
    public fun dequeue(member: UUID): Boolean = synchronized(lock) { queue.remove(member) != null }

    /** Closes the pool: its games end and its queue empties; inside a game's handler see [GamePool]. Idempotent. */
    override fun close() {
        closeIntake()
        GameTurn.afterwards(action = scope::close)
    }

    internal fun start() {
        scope.resources.onClosing(::shutdown)
        requestReconcile()
    }

    private fun refused(member: GameMember, reason: GameRefused.Reason): GameRefused = GameRefused(spec.id, member.name, reason)

    private fun place(member: GameMember): Pair<Game<S>, GameParticipant>? {
        val candidates = synchronized(lock) { instances.toList() }.filter { it.acceptsJoins }.sortedByDescending { it.players.size }
        for (game in candidates) {
            val joined = game.join(member)
            if (joined is SculkResult.Success) return game to joined.value
        }
        return null
    }

    private fun grow() {
        val venueCount = venues.capacity
        val wanted = synchronized(lock) {
            if (closed) return
            val withRoom = instances.count { it.acceptsJoins }
            val forQueue = if (queue.isEmpty()) 0 else ceilDiv(queue.size, spec.maxPlayers)
            val free = minOf(settings.maxGames - instances.count { !it.isEnded }, venueCount - instances.size) - opening
            minOf(maxOf(settings.idleGames, forQueue) - withRoom - opening, free).coerceAtLeast(0).also { opening += it }
        }
        // In the parent: closing the pool while a venue is prepared must not lose it, so open gives it back instead.
        repeat(wanted) { if (!launch(parent) { open() }) synchronized(lock) { opening-- } }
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
                val game = startAt(venue)
                synchronized(lock) {
                    opening--
                    if (game != null) instances += game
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

    // Null once the pool has closed, or when the game could not start; a close right after ends it with the pool's scope.
    private fun startAt(venue: GameVenue): Game<S>? {
        if (closed) return null
        return try {
            service.start(spec, venue, scope)
        } catch (failure: Throwable) {
            // An error too, as a handler that fails to link: the game has ended again, and only its venue is left to give back.
            if (!scope.isClosed) scope.failures.report(SculkFailure.OperationFailed("start a game of ${spec.id}", failure))
            null
        }
    }

    private fun ended(game: Game<S>, venue: GameVenue) {
        val returning = launchNextTick(parent) {
            try {
                venues.release(venue)
            } finally {
                synchronized(lock) { instances.remove(game) }
            }
            reconcile()
        }
        if (!returning) synchronized(lock) { instances.remove(game) }
    }

    private fun requestReconcile() {
        if (reconcileQueued.compareAndSet(false, true)) {
            val launched = launchNextTick(scope) {
                reconcileQueued.set(false)
                reconcile()
            }
            if (!launched) reconcileQueued.set(false)
        }
    }

    private suspend fun reconcile(): Unit = placing.withLock {
        placeWaiting()
        grow()
    }

    private fun placeWaiting() {
        while (true) {
            val queued = synchronized(lock) { if (closed) null else queue.values.firstOrNull() } ?: return
            val member = queued.member
            val gone = service.gameOf(member.id) != null || admissionRules(spec, spec.id, member) != null
            val placed = if (gone) null else place(member)
            if (!gone && placed == null && service.gameOf(member.id) == null) return
            val waited = synchronized(lock) { queue.remove(member.id, queued) }
            // They were taken out of the queue while they joined, as by quitting, so what they joined as leaves the game too.
            if (placed != null && !waited) placed.first.withdraw(placed.second)
        }
    }

    private fun closeIntake() {
        synchronized(lock) {
            closed = true
            queue.clear()
        }
    }

    private fun shutdown() {
        closeIntake()
        synchronized(lock) { instances.toList() }.forEach(Game<S>::end)
    }

    // Never inline, even on the global tick: the caller may be a game's handler, holding that game's lock.
    private fun launchNextTick(scope: SculkScope, block: suspend () -> Unit): Boolean = launch(scope, CoroutineStart.UNDISPATCHED) {
        delayTicks(1)
        block()
    }

    private fun launch(scope: SculkScope, start: CoroutineStart = CoroutineStart.DEFAULT, block: suspend () -> Unit): Boolean {
        if (scope.isClosed) return false
        return try {
            scope.launch(start = start) { block() }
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
