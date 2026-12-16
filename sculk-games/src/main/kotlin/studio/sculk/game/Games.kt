package studio.sculk.game

import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Starts games on one platform, [host], and keeps each member in at most one of them. A plugin has
 * one: the Paper module's `PaperGames(runtime)`, or `GameTester`'s in tests. A platform without one
 * makes its own with its [GameHost]; games and pools belong to [scope] unless a call names another.
 *
 * Thread-safe.
 */
@SculkExperimental
public class Games(public val scope: SculkScope, public val host: GameHost) {
    private val members = ConcurrentHashMap<UUID, Game<*>>()
    private val live = CopyOnWriteArrayList<Game<*>>()
    private val pools = CopyOnWriteArrayList<GamePool<*>>()
    private val numbers = ConcurrentHashMap<String, AtomicInteger>()

    /** Every game started here that has not ended, oldest first. */
    public val running: List<Game<*>> get() = live.toList()

    /**
     * Starts a game of [spec], played at [venue] if given, owned by [scope]: it enters its initial
     * state at once, on this thread. Throws [IllegalStateException] for a closed [scope]. When starting
     * throws, the game has ended and released whoever its handlers let join.
     */
    public fun <S : Any> start(spec: GameSpec<S>, venue: GameVenue? = null, scope: SculkScope = this.scope): Game<S> {
        check(!scope.isClosed) { "Cannot start ${spec.id} in closed scope '${scope.name}'." }
        val number = numbers.computeIfAbsent(spec.id) { AtomicInteger() }.incrementAndGet()
        val game = Game(spec, "${spec.id}-$number", venue, host, scope, this)
        live += game
        game.whenEnded { live.remove(game) }
        try {
            game.start()
        } catch (failure: Throwable) {
            game.abandon(failure)
            throw failure
        }
        return game
    }

    /**
     * Opens a pool of up to [GamePool.capacity] concurrent games of [spec], each at a venue from
     * [venues], with a queue that places members in the next game with room; see [GamePool].
     * Throws [IllegalStateException] for a closed [scope].
     */
    public fun <S : Any> pool(
        spec: GameSpec<S>,
        venues: GameVenues,
        settings: PoolSettings = PoolSettings(),
        scope: SculkScope = this.scope,
    ): GamePool<S> {
        check(!scope.isClosed) { "Cannot open a pool of ${spec.id} in closed scope '${scope.name}'." }
        val pool = GamePool(this, spec, venues, settings, scope)
        pools += pool
        pool.scope.resources.onClose { pools.remove(pool) }
        pool.start()
        return pool
    }

    /** The game [member] is in, or null when they are in none started here. */
    public fun gameOf(member: UUID): Game<*>? = members[member]

    /**
     * [member] left the server: they leave every queue, and their game keeps their place or lets them
     * go as its [RejoinPolicy] says. A platform calls this as a player quits.
     */
    public fun disconnected(member: UUID) {
        pools.forEach { it.dequeue(member) }
        members[member]?.disconnect(member)
    }

    /**
     * [member] is back on the server: when a game kept their place, they take it again and that game
     * is returned; otherwise null. A platform calls this as a player joins.
     */
    public fun reconnected(member: GameMember): Game<*>? {
        val game = members[member.id] ?: return null
        return game.takeIf { it.reconnect(member) }
    }

    // Only for a member with no claim, one of [game] itself included: that one is still being released.
    internal fun claim(member: UUID, game: Game<*>): Boolean = members.putIfAbsent(member, game) == null

    internal fun release(member: UUID, game: Game<*>) {
        members.remove(member, game)
    }

    override fun toString(): String = "Games(${live.size} running)"
}

/** Puts players on teams; pure, so balancing is tested without a game. */
internal object TeamBalancer {
    /** The team with the fewest players that has room under [maxPerTeam], the first declared on a tie; null when all are full. */
    fun smallest(sizes: List<Int>, maxPerTeam: Int?): Int? =
        sizes.indices.filter { maxPerTeam == null || sizes[it] < maxPerTeam }.minByOrNull { sizes[it] }

    /**
     * Each player's team after balancing, given [current] teams in join order (null for none): the
     * unplaced go to the smallest team, then the latest joiner of the largest team moves to the
     * smallest until no two teams differ by more than one. A player stays null when every team is full.
     */
    fun balance(current: List<Int?>, teams: Int, maxPerTeam: Int?): List<Int?> {
        val placed = current.toMutableList()
        val sizes = MutableList(teams) { team -> placed.count { it == team } }
        placed.indices.filter { placed[it] == null }.forEach { player ->
            smallest(sizes, maxPerTeam)?.let { team ->
                placed[player] = team
                sizes[team]++
            }
        }
        while (true) {
            val largest = sizes.indices.maxBy { sizes[it] }
            val smallest = sizes.indices.minBy { sizes[it] }
            if (sizes[largest] - sizes[smallest] <= 1) break
            val mover = placed.indices.last { placed[it] == largest }
            placed[mover] = smallest
            sizes[largest]--
            sizes[smallest]++
        }
        return placed
    }
}
