package studio.sculk.game

import net.kyori.adventure.text.format.TextColor
import studio.sculk.annotation.SculkExperimental
import kotlin.reflect.KClass

/** Marks the game DSL so a nested block cannot reach an outer builder by accident. */
@SculkExperimental
@DslMarker
public annotation class GameDsl

/**
 * Declares a game whose states are values of [S], starting in [initial]. States are usually a
 * sealed hierarchy, objects for plain phases and data classes for phases that carry data, or an
 * enum; name the type, as `gameSpec<Phase>(...)`, so a sealed hierarchy is not narrowed to the
 * initial state's own type.
 *
 * ```kotlin
 * val duel = gameSpec<Phase>("duel", Phase.Lobby) {
 *     players(min = 2, max = 2)
 *     state(Phase.Lobby) {
 *         countdown(ticks = 200, belowMinimum = BelowMinimum.Restart) { transition(Phase.Fight) }
 *     }
 *     state(Phase.Fight) {
 *         onEliminate { if (game.players.size <= 1) transition(Phase.Over(game.players.firstOrNull())) }
 *     }
 *     state<Phase.Over> {
 *         timer(ticks = 100) { end() }
 *     }
 * }
 * ```
 *
 * Throws [IllegalArgumentException] for a blank id, a player range that is empty or below one, or
 * one state value declared twice.
 */
@SculkExperimental
public fun <S : Any> gameSpec(id: String, initial: S, build: GameSpecBuilder<S>.() -> Unit): GameSpec<S> =
    GameSpecBuilder(id, initial).apply(build).build()

/**
 * An immutable game definition: its states and what each does, its player limits and its rules.
 * One spec starts any number of [Game]s.
 */
@SculkExperimental
public class GameSpec<S : Any> internal constructor(
    /** Names the game in logs, failures and instance names, such as `duel-3`. */
    public val id: String,
    /** The state every game of this spec starts in. */
    public val initial: S,
    /** The fewest players a countdown with a minimum rule waits for. */
    public val minPlayers: Int,
    /** The most players a game takes; spectators do not count. */
    public val maxPlayers: Int,
    /** The permission a member needs to join or spectate, or null for none. */
    public val permission: String?,
    /** Whether members may join as spectators. */
    public val spectators: Boolean,
    /** What happens to a player who disconnects while the game runs. */
    public val rejoin: RejoinPolicy,
    /** The teams, or null for a game without them. */
    public val teams: TeamsSpec?,
    /** Whether a game ends by itself once no players remain in a state that takes no joins. */
    public val endWhenEmpty: Boolean,
    internal val admit: ((GameMember) -> String?)?,
    internal val hooks: Hooks<S>,
    internal val onStart: List<(GameContext<S, S>) -> Unit>,
    internal val onEnd: List<(GameContext<S, S>) -> Unit>,
    private val exact: Map<S, StateSpec<S>>,
    private val typed: List<StateSpec<S>>,
) {
    // A value declared on its own wins over a type block; among type blocks the first declared wins.
    internal fun stateFor(state: S): StateSpec<S>? = exact[state] ?: typed.firstOrNull { it.matches(state) }

    /** Whether a game in [state] takes new players. */
    public fun acceptsJoins(state: S): Boolean = stateFor(state)?.joinable ?: (state == initial)

    override fun toString(): String = "GameSpec($id, $minPlayers to $maxPlayers players)"
}

/** What happens to a player who disconnects from a game that is running, rather than waiting for players. */
@SculkExperimental
public sealed class RejoinPolicy {
    /** They leave the game as they disconnect. */
    @SculkExperimental
    public data object Never : RejoinPolicy()

    /** Their place is kept for [ticks]; coming back within it resumes where they were, after it they leave. */
    @SculkExperimental
    public data class Within(public val ticks: Int) : RejoinPolicy() {
        init {
            require(ticks > 0) { "A rejoin window is at least one tick, but was $ticks." }
        }
    }

    /** Their place is kept until the game ends. */
    @SculkExperimental
    public data object UntilEnd : RejoinPolicy()
}

/**
 * What a countdown does while fewer players than its minimum are connected. Checked when the
 * state is entered and whenever a player joins, leaves, disconnects, comes back or is eliminated.
 */
@SculkExperimental
public sealed class BelowMinimum<out S : Any> {
    /** Counts down regardless. */
    @SculkExperimental
    public data object Continue : BelowMinimum<Nothing>()

    /** Stops, and counts on from where it stopped once enough players are back. */
    @SculkExperimental
    public data object Pause : BelowMinimum<Nothing>()

    /** Stops and goes back to its full length, and counts down again once enough players are back. */
    @SculkExperimental
    public data object Restart : BelowMinimum<Nothing>()

    /** Stops for good and moves the game to [to]. */
    @SculkExperimental
    public data class Cancel<out S : Any>(public val to: S) : BelowMinimum<S>()
}

/** One team a game can have; [name] is a MiniMessage template such as `<red>Red`, [color] colours names and armour. */
@SculkExperimental
public data class TeamSpec(public val id: String, public val name: String, public val color: TextColor) {
    init {
        require(id.isNotBlank()) { "A team id is not blank." }
    }
}

/** When players are put on teams. */
@SculkExperimental
public enum class TeamAssignment {
    /** As each player joins, onto the team with the fewest players. */
    ON_JOIN,

    /** Only when the game calls `Game.balanceTeams`; until then players may pick with `Game.chooseTeam`. */
    MANUAL,
}

/** A game's teams and their rules. */
@SculkExperimental
public class TeamsSpec internal constructor(
    public val teams: List<TeamSpec>,
    /** The most players on one team, or null for no limit but the game's. */
    public val maxPerTeam: Int?,
    /** Whether teammates can hurt each other. */
    public val friendlyFire: Boolean,
    public val assignment: TeamAssignment,
    /** How many more players a team may have than the smallest one when a player picks it. */
    public val maxImbalance: Int,
)

/** Builds the teams of a game; see [GameSpecBuilder.teams]. */
@SculkExperimental
@GameDsl
public class TeamsBuilder internal constructor() {
    private val teams = mutableListOf<TeamSpec>()

    /** The most players on one team, or null for no limit but the game's. */
    public var maxPerTeam: Int? = null

    /** Whether teammates can hurt each other; off by default. */
    public var friendlyFire: Boolean = false

    /** When players are put on teams; as they join by default. */
    public var assignment: TeamAssignment = TeamAssignment.ON_JOIN

    /** How many more players a team may have than the smallest one when a player picks it; one by default. */
    public var maxImbalance: Int = 1

    /** Adds a team; teams are balanced and tie-broken in the order they are added. */
    public fun team(id: String, name: String, color: TextColor) {
        require(teams.none { it.id == id }) { "The team '$id' is declared twice." }
        teams += TeamSpec(id, name, color)
    }

    internal fun build(): TeamsSpec {
        require(teams.size >= 2) { "A game with teams declares at least two, but declared ${teams.size}." }
        maxPerTeam?.let { require(it >= 1) { "A team holds at least one player, but maxPerTeam was $it." } }
        require(maxImbalance >= 1) { "maxImbalance is at least one, but was $maxImbalance." }
        return TeamsSpec(teams.toList(), maxPerTeam, friendlyFire, assignment, maxImbalance)
    }
}

/** Handlers for what happens to participants; declared for the whole game or for one state. */
@SculkExperimental
@GameDsl
public sealed class GameHandlers<S : Any, T : S> {
    internal val hooks = Hooks<S>()

    // A handler of a state block only ever runs while the game is in a state that block matched.
    @Suppress("UNCHECKED_CAST")
    internal fun narrow(context: GameContext<S, S>): GameContext<S, T> = context as GameContext<S, T>

    /** Runs [handler] when a member joins, as a player or a spectator ([GameParticipant.role] says which). */
    public fun onJoin(handler: GameContext<S, T>.(GameParticipant) -> Unit) {
        hooks.join += { context, participant -> narrow(context).handler(participant) }
    }

    /** Runs [handler] when a participant leaves, for [LeaveReason]; not when the game ends, which `onEnd` covers. */
    public fun onLeave(handler: GameContext<S, T>.(GameParticipant, LeaveReason) -> Unit) {
        hooks.leave += { context, participant, reason -> narrow(context).handler(participant, reason) }
    }

    /** Runs [handler] when a player disconnects and keeps their place under the game's [RejoinPolicy]. */
    public fun onDisconnect(handler: GameContext<S, T>.(GameParticipant) -> Unit) {
        hooks.disconnect += { context, participant -> narrow(context).handler(participant) }
    }

    /** Runs [handler] when a disconnected player comes back to their place. */
    public fun onRejoin(handler: GameContext<S, T>.(GameParticipant) -> Unit) {
        hooks.rejoin += { context, participant -> narrow(context).handler(participant) }
    }

    /** Runs [handler] when a player is eliminated and becomes a spectator. */
    public fun onEliminate(handler: GameContext<S, T>.(GameParticipant) -> Unit) {
        hooks.eliminate += { context, participant -> narrow(context).handler(participant) }
    }
}

/** Builds a [GameSpec]; see [gameSpec]. */
@SculkExperimental
public class GameSpecBuilder<S : Any> internal constructor(private val id: String, private val initial: S) : GameHandlers<S, S>() {
    private var minPlayers = 1
    private var maxPlayers = Int.MAX_VALUE
    private var teams: TeamsSpec? = null
    private var admit: ((GameMember) -> String?)? = null
    private val onStart = mutableListOf<(GameContext<S, S>) -> Unit>()
    private val onEnd = mutableListOf<(GameContext<S, S>) -> Unit>()
    private val exact = linkedMapOf<S, StateSpec<S>>()
    private val typed = mutableListOf<StateSpec<S>>()

    /** The permission a member needs to join or spectate, or null for none. */
    public var permission: String? = null

    /** Whether members may join as spectators; true by default. */
    public var spectators: Boolean = true

    /** What happens to a player who disconnects while the game runs; they leave by default. */
    public var rejoin: RejoinPolicy = RejoinPolicy.Never

    /** Whether a game ends by itself once no players remain in a state that takes no joins; true by default. */
    public var endWhenEmpty: Boolean = true

    /** Takes [min] to [max] players; one to unlimited by default. */
    public fun players(min: Int, max: Int) {
        require(min >= 1 && max >= min) { "A game takes at least one player and max is at least min, but was $min to $max." }
        minPlayers = min
        maxPlayers = max
    }

    /** Gives the game teams. */
    public fun teams(build: TeamsBuilder.() -> Unit) {
        teams = TeamsBuilder().apply(build).build()
    }

    /**
     * Admits a member only when [rule] returns null; otherwise the join is refused with
     * [GameRefused.Reason.NOT_PERMITTED] and what [rule] returned as the detail. Runs on the joining
     * thread under the game's lock: keep it to a lookup.
     */
    public fun admit(rule: (GameMember) -> String?) {
        admit = rule
    }

    /** Runs [handler] once as the game starts, before its initial state is entered. */
    public fun onStart(handler: GameContext<S, S>.() -> Unit) {
        onStart += { context -> context.handler() }
    }

    /**
     * Runs [handler] once as the game ends, after its last state is left and while every participant
     * is still in it: the moment for rewards and statistics. Participants are released afterwards.
     */
    public fun onEnd(handler: GameContext<S, S>.() -> Unit) {
        onEnd += { context -> context.handler() }
    }

    /** Declares what the game does while its state equals [value]. */
    public fun <T : S> state(value: T, build: StateBuilder<S, T>.() -> Unit) {
        require(value !in exact) { "The state $value is declared twice." }
        exact[value] = StateBuilder<S, T>(value.toString(), { it == value }, value == initial).apply(build).build()
    }

    /** Declares what the game does while its state is a [type], such as a data class carrying the winner. */
    public fun <T : S> state(type: KClass<T>, build: StateBuilder<S, T>.() -> Unit) {
        val description = type.simpleName ?: type.toString()
        typed += StateBuilder<S, T>(description, { type.isInstance(it) }, type.isInstance(initial)).apply(build).build()
    }

    /** Declares what the game does while its state is a [T]. */
    public inline fun <reified T : S> state(noinline build: StateBuilder<S, T>.() -> Unit) {
        state(T::class, build)
    }

    internal fun build(): GameSpec<S> {
        require(id.isNotBlank()) { "A game id is not blank." }
        teams?.maxPerTeam?.let { perTeam ->
            val room = perTeam.toLong() * (teams?.teams?.size ?: 0)
            require(room >= minPlayers) { "The teams hold $room players, fewer than the $minPlayers the game needs." }
        }
        return GameSpec(
            id, initial, minPlayers, maxPlayers, permission, spectators, rejoin, teams, endWhenEmpty, admit, hooks,
            onStart.toList(), onEnd.toList(), exact.toMap(), typed.toList(),
        )
    }
}

/** Builds what a game does in one state; see [GameSpecBuilder.state]. Everything it starts ends when the state is left. */
@SculkExperimental
public class StateBuilder<S : Any, T : S> internal constructor(
    private val description: String,
    private val matches: (S) -> Boolean,
    initial: Boolean,
) : GameHandlers<S, T>() {
    private val enter = mutableListOf<(GameContext<S, S>) -> Unit>()
    private val exit = mutableListOf<(GameContext<S, S>) -> Unit>()
    private val every = mutableListOf<RepeatSpec<S>>()
    private var timer: TimerSpec<S>? = null

    /** Whether the game takes new players in this state; true for the initial state and false for the others unless set. */
    public var joinable: Boolean = initial

    /** Runs [handler] as the state is entered, after its timer started. */
    public fun onEnter(handler: GameContext<S, T>.() -> Unit) {
        enter += { context -> narrow(context).handler() }
    }

    /** Runs [handler] as the state is left, before its scope closes. */
    public fun onExit(handler: GameContext<S, T>.() -> Unit) {
        exit += { context -> narrow(context).handler() }
    }

    /**
     * Runs [then] once [ticks] have passed in this state, unseen by players: the length of an ending
     * screen, a round's time limit. A state has one timer or countdown at most.
     */
    public fun timer(ticks: Int, then: GameContext<S, T>.() -> Unit) {
        setTimer(ticks, visible = false, label = "", BelowMinimum.Continue, minPlayers = null, then)
    }

    /**
     * Counts [ticks] down where participants see it and runs [then] at zero. Participants see it as
     * the platform shows countdowns, such as a boss bar and titles, under [label]. While fewer than
     * [minPlayers] players are connected, the game's minimum unless set, [belowMinimum] decides what
     * it does; it pauses by default. A state has one timer or countdown at most.
     */
    public fun countdown(
        ticks: Int,
        label: String = "",
        belowMinimum: BelowMinimum<S> = BelowMinimum.Pause,
        minPlayers: Int? = null,
        then: GameContext<S, T>.() -> Unit,
    ) {
        setTimer(ticks, visible = true, label, belowMinimum, minPlayers, then)
    }

    /** Runs [action] every [periodTicks] while the game is in this state, first [periodTicks] after it is entered. */
    public fun every(periodTicks: Int, action: GameContext<S, T>.() -> Unit) {
        require(periodTicks >= 1) { "A repeat runs every tick at most, not every $periodTicks." }
        every += RepeatSpec(periodTicks) { context -> narrow(context).action() }
    }

    private fun setTimer(
        ticks: Int,
        visible: Boolean,
        label: String,
        belowMinimum: BelowMinimum<S>,
        minPlayers: Int?,
        then: GameContext<S, T>.() -> Unit,
    ) {
        require(ticks >= 1) { "A timer lasts at least one tick, but was $ticks." }
        require(minPlayers == null || minPlayers >= 1) { "A countdown's minimum is at least one player, but was $minPlayers." }
        check(timer == null) { "The state $description already has a timer; a state has one at most." }
        timer = TimerSpec(ticks, visible, label, belowMinimum, minPlayers) { context -> narrow(context).then() }
    }

    internal fun build(): StateSpec<S> =
        StateSpec(description, matches, joinable, hooks, enter.toList(), exit.toList(), timer, every.toList())
}

internal class Hooks<S : Any> {
    val join = mutableListOf<(GameContext<S, S>, GameParticipant) -> Unit>()
    val leave = mutableListOf<(GameContext<S, S>, GameParticipant, LeaveReason) -> Unit>()
    val disconnect = mutableListOf<(GameContext<S, S>, GameParticipant) -> Unit>()
    val rejoin = mutableListOf<(GameContext<S, S>, GameParticipant) -> Unit>()
    val eliminate = mutableListOf<(GameContext<S, S>, GameParticipant) -> Unit>()
}

internal class StateSpec<S : Any>(
    val description: String,
    val matches: (S) -> Boolean,
    val joinable: Boolean,
    val hooks: Hooks<S>,
    val enter: List<(GameContext<S, S>) -> Unit>,
    val exit: List<(GameContext<S, S>) -> Unit>,
    val timer: TimerSpec<S>?,
    val every: List<RepeatSpec<S>>,
)

internal class TimerSpec<S : Any>(
    val ticks: Int,
    val visible: Boolean,
    val label: String,
    val belowMinimum: BelowMinimum<S>,
    val minPlayers: Int?,
    val then: (GameContext<S, S>) -> Unit,
)

internal class RepeatSpec<S : Any>(val periodTicks: Int, val action: (GameContext<S, S>) -> Unit)
