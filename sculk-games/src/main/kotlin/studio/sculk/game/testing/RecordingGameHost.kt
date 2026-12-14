package studio.sculk.game.testing

import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.LocalEventBus
import studio.sculk.event.SculkEvents
import studio.sculk.event.node
import studio.sculk.execution.SculkScope
import studio.sculk.game.CountdownFrame
import studio.sculk.game.Game
import studio.sculk.game.GameHost
import studio.sculk.game.GameParticipant
import studio.sculk.game.LeaveReason
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [GameHost] that records what a platform would be asked to do, for tests of game flow without a
 * server: who was admitted, released, made a spectator, disconnected and reconnected, and every
 * countdown frame shown. It saves and restores nothing, as there is no player to save.
 *
 * Events: each game gets its own bus, which [fire] delivers to. Every event fired reaches every
 * handler of that game, as the bus cannot tell whom an event is about; a test fires only events about
 * the game's participants. Thread-safe.
 */
@SculkExperimental
public class RecordingGameHost : GameHost {
    /** One thing a game asked of the host. */
    @SculkExperimental
    public data class Call(
        public val kind: Kind,
        public val game: String,
        public val member: String,
        public val reason: LeaveReason? = null,
    ) {
        override fun toString(): String = "$kind $member in $game${reason?.let { " ($it)" } ?: ""}"
    }

    /** Which [GameHost] member was called. */
    @SculkExperimental
    public enum class Kind { ADMITTED, RELEASED, ROLE_CHANGED, DISCONNECTED, RECONNECTED }

    private val recorded = CopyOnWriteArrayList<Call>()
    private val frames = ConcurrentHashMap<String, CopyOnWriteArrayList<CountdownFrame?>>()
    private val buses = ConcurrentHashMap<Game<*>, LocalEventBus>()

    /** Every call, in order. */
    public val calls: List<Call> get() = recorded.toList()

    /** The calls of [kind], in order. */
    public fun calls(kind: Kind): List<Call> = recorded.filter { it.kind == kind }

    /** Every countdown frame [game] showed, in order; null where it hid its countdown. */
    public fun frames(game: Game<*>): List<CountdownFrame?> = frames[game.name]?.toList().orEmpty()

    /** Forgets every recorded call and frame. */
    public fun clear() {
        recorded.clear()
        frames.clear()
    }

    /** Delivers [event] to [game]'s handlers, `listen` and then `observe` ones, as the platform would fire it; returns it. */
    public suspend fun <E : Any> fire(game: Game<*>, event: E): E = busOf(game).fire(event)

    override fun admitted(game: Game<*>, participant: GameParticipant) {
        recorded += Call(Kind.ADMITTED, game.name, participant.name)
    }

    override fun released(game: Game<*>, participant: GameParticipant, reason: LeaveReason) {
        recorded += Call(Kind.RELEASED, game.name, participant.name, reason)
    }

    override fun roleChanged(game: Game<*>, participant: GameParticipant) {
        recorded += Call(Kind.ROLE_CHANGED, game.name, participant.name)
    }

    override fun disconnected(game: Game<*>, participant: GameParticipant) {
        recorded += Call(Kind.DISCONNECTED, game.name, participant.name)
    }

    override fun reconnected(game: Game<*>, participant: GameParticipant) {
        recorded += Call(Kind.RECONNECTED, game.name, participant.name)
    }

    override fun countdown(game: Game<*>, frame: CountdownFrame?) {
        frames.computeIfAbsent(game.name) { CopyOnWriteArrayList() } += frame
    }

    override fun events(game: Game<*>, scope: SculkScope): SculkEvents = busOf(game).node(scope)

    private fun busOf(game: Game<*>): LocalEventBus = buses.computeIfAbsent(game) { owner ->
        val bus = LocalEventBus(owner.scope) { type, failure ->
            throw AssertionError("A handler of ${type.simpleName} in ${owner.name} failed", failure)
        }
        owner.scope.resources.onClose { buses.remove(owner) }
        bus
    }
}
