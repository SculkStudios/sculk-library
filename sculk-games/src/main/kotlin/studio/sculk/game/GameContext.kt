package studio.sculk.game

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.SculkEvents
import studio.sculk.execution.SculkScope
import studio.sculk.task.delayed

/**
 * What a handler of a game sees: the [game], the [state] it runs for and the [scope] that owns
 * what it starts. In a state's handlers [scope] is that state's: listeners, tasks and HUDs
 * registered in it end when the state is left. In handlers declared for the whole game it is the
 * game's scope.
 *
 * Handlers run one at a time under the game's lock, on whichever thread changed the game: a joining
 * player's, the global context for timers. A transition or end asked for inside a handler happens
 * after the handler returns. A `listen` handler of [events] is one of them.
 */
@SculkExperimental
@GameDsl
public class GameContext<S : Any, out T : S> internal constructor(
    public val game: Game<S>,
    public val state: T,
    public val scope: SculkScope,
    private val generation: Long?,
    private val eventSource: () -> SculkEvents,
) {
    /**
     * Events about this game's participants, players and spectators, whose handlers end with [scope]. A
     * `listen` handler runs on the thread firing the event, so it may cancel it, and like every handler under
     * the game's lock: it is skipped once the state was left or the game ended, and a transition it asks for
     * happens after it returns. An `observe` handler suspends and runs outside the lock, so check the state
     * again before acting on it. One case is weaker: for an event another game's handler fires while this
     * game is changing on another thread, a `listen` handler runs without the lock, as a handler never waits
     * for another game.
     */
    public val events: SculkEvents by lazy { eventSource() }

    /** The game's players, in join order; shorthand for `game.players`. */
    public val players: List<GameParticipant> get() = game.players

    /** Moves the game to [to] once this handler returns; see [Game.transition]. */
    public fun transition(to: S) {
        game.transition(to)
    }

    /** Ends the game once this handler returns; see [Game.end]. */
    public fun end() {
        game.end()
    }

    /**
     * Runs [action] under the game's lock after [ticks], unless the state was left or the game ended
     * by then. In a handler declared for the whole game it runs unless the game ended.
     */
    public fun after(ticks: Int, action: GameContext<S, T>.() -> Unit): Job = scope.delayed(ticks) {
        game.runIfCurrent(generation) { action() }
    }

    /** Starts [block] in [scope], in the global context unless it switches; it is cancelled when [scope] closes. */
    public fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    override fun toString(): String = "GameContext(${game.name} in $state)"
}
