package studio.sculk.game

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.SculkEvents
import studio.sculk.execution.SculkScope

/**
 * What a platform does for the games it hosts: saving and restoring players, showing countdowns,
 * delivering events. The Paper module implements it; `RecordingGameHost` records every call in tests.
 *
 * Every member is called under the calling game's lock, from whichever thread changed the game:
 * it must not block, and world work for a player goes to that player's own thread. Calls for one
 * participant arrive in order: admitted, then any role changes, disconnects and reconnects, then
 * released exactly once. A member's next game admits them only after [released] returned for this one, and
 * so does this one: until then a join is refused with [GameRefused.Reason.ALREADY_JOINED].
 */
@SculkExperimental
public interface GameHost {
    /** [participant] joined [game] as a player or a spectator; a platform saves now what [released] restores. */
    public fun admitted(game: Game<*>, participant: GameParticipant) {}

    /** [participant] left [game] for [reason]; a platform restores what it saved, if they are still online. */
    public fun released(game: Game<*>, participant: GameParticipant, reason: LeaveReason) {}

    /** [participant]'s role changed, such as a player eliminated to spectating. */
    public fun roleChanged(game: Game<*>, participant: GameParticipant) {}

    /** [participant] disconnected and [game] keeps their place; a platform puts their own state back before they go. */
    public fun disconnected(game: Game<*>, participant: GameParticipant) {}

    /** [participant] came back to their place in [game]; a platform restores their state in the game. */
    public fun reconnected(game: Game<*>, participant: GameParticipant) {}

    /**
     * [game]'s visible countdown changed to [frame], or ended when [frame] is null. Called when the
     * whole second shown changes, when it pauses or resumes, and when the players it waits for change.
     */
    public fun countdown(game: Game<*>, frame: CountdownFrame?) {}

    /** Events about [game]'s participants, whose handlers end when [scope] closes. */
    public fun events(game: Game<*>, scope: SculkScope): SculkEvents
}

/** A countdown as participants should see it. */
@SculkExperimental
public data class CountdownFrame(
    /** The countdown's label, as its state declared it. */
    public val label: String,
    public val remainingTicks: Int,
    public val totalTicks: Int,
    /** Whether it waits for players, under a pause or restart rule. */
    public val paused: Boolean,
    /** How many more connected players it needs before it counts down; zero when it has enough. */
    public val playersNeeded: Int,
) {
    /** The whole seconds left, rounded up: 1 until the last tick. */
    public val seconds: Int get() = (remainingTicks + TICKS_PER_SECOND - 1) / TICKS_PER_SECOND

    /** How much is left, from 1 at the start to 0 at the end. */
    public val progress: Float get() = if (totalTicks == 0) 0f else remainingTicks.toFloat() / totalTicks

    private companion object {
        const val TICKS_PER_SECOND = 20
    }
}

/**
 * Where one game is played: an arena, a copy of a template world, a slice of a big map. The
 * Paper module's arenas are venues; a game started without one has none.
 */
@SculkExperimental
public interface GameVenue {
    /** Names the venue in logs and diagnostics. */
    public val name: String
}

/**
 * Hands out venues to a [GamePool]: a fixed set of arenas, or a fresh copy of a template per game.
 * Called on the pool's coroutines, which run in the global context.
 */
@SculkExperimental
public interface GameVenues {
    /** The most venues in use at once; the pool never asks for more. */
    public val capacity: Int get() = Int.MAX_VALUE

    /** A venue for a new game, made ready to play; fails when none can be made, which the pool reports. */
    public suspend fun acquire(): SculkResult<GameVenue>

    /** Takes back [venue] once its game has ended and every participant has been released. */
    public suspend fun release(venue: GameVenue)
}
