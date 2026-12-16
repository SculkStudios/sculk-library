package studio.sculk.game

import kotlinx.coroutines.Job
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Someone who can join a game: a player as the game sees them, with no platform type. The Paper
 * module makes one from a `Player`; tests make one with [of].
 */
@SculkExperimental
public interface GameMember {
    public val id: UUID

    public val name: String

    /** Whether the member holds [permission]. Called on the joining thread. */
    public fun hasPermission(permission: String): Boolean

    @SculkExperimental
    public companion object {
        /** A member holding [permissions], or every permission when [permissions] is null. */
        public fun of(id: UUID, name: String, permissions: Set<String>? = null): GameMember = SimpleMember(id, name, permissions?.toSet())
    }
}

private class SimpleMember(override val id: UUID, override val name: String, private val permissions: Set<String>?) : GameMember {
    override fun hasPermission(permission: String): Boolean = permissions == null || permission in permissions

    override fun equals(other: Any?): Boolean = other is GameMember && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = name
}

/** How someone takes part in a game. */
@SculkExperimental
public enum class ParticipantRole {
    /** Plays and counts towards the game's limits. */
    PLAYER,

    /** Watches; joined as a spectator or was eliminated. */
    SPECTATOR,
}

/** Why a participant left a game. */
@SculkExperimental
public enum class LeaveReason {
    /** They chose to leave. */
    LEFT,

    /** The game or the plugin removed them. */
    KICKED,

    /** They disconnected and the game kept no place for them, or their rejoin window ran out. */
    DISCONNECTED,

    /** The game ended. */
    GAME_ENDED,
}

/**
 * A typed slot for data a game or a participant carries, such as kills or whether a bed still
 * stands; [initial] makes the value the first time it is read. Keys compare by identity: declare
 * each once, as a top-level `val`.
 */
@SculkExperimental
public class GameKey<T : Any>(public val name: String, internal val initial: () -> T) {
    override fun toString(): String = "GameKey($name)"
}

/**
 * One member's part in one game, from joining until leaving. Read from any thread; the game
 * changes it under its own lock.
 */
@SculkExperimental
public class GameParticipant internal constructor(
    member: GameMember,
    public val game: Game<*>,
    /** Closes when the participant leaves the game or it ends: for their own tasks, listeners and HUDs. */
    public val scope: SculkScope,
    internal val order: Long,
) {
    /** Who takes part, as they last joined: a player who came back to their place is here as they are now, not as they left. */
    @Volatile
    public var member: GameMember = member
        internal set

    public val id: UUID get() = member.id

    public val name: String get() = member.name

    /** Playing, or spectating after joining as a spectator or being eliminated. */
    @Volatile
    public var role: ParticipantRole = ParticipantRole.PLAYER
        internal set

    /** Whether they were a player and were eliminated. */
    @Volatile
    public var isEliminated: Boolean = false
        internal set

    /** False while they are disconnected and the game keeps their place. */
    @Volatile
    public var isConnected: Boolean = true
        internal set

    /** Their team, or null in a game without teams or before they are put on one. */
    @Volatile
    public var team: GameTeam? = null
        internal set

    /** Whether they are a player, not a spectator. */
    public val isPlaying: Boolean get() = role == ParticipantRole.PLAYER

    private val points = AtomicInteger()
    private val data = ConcurrentHashMap<GameKey<*>, Any>()

    /** Their score; starts at zero. */
    public val score: Int get() = points.get()

    /** Adds [points], which may be negative, to their score and returns the new score. Any thread. */
    public fun addScore(points: Int): Int = this.points.addAndGet(points)

    /** Their value for [key], made on first read. Any thread; the value itself is shared, not copied. */
    public fun <T : Any> data(key: GameKey<T>): T = dataOf(data, key)

    @Volatile
    internal var grace: Job? = null

    override fun toString(): String = "$name in ${game.name}"
}

/** One team of a game. */
@SculkExperimental
public class GameTeam internal constructor(public val spec: TeamSpec, private val game: Game<*>) {
    public val id: String get() = spec.id

    private val points = AtomicInteger()

    /** Everyone on the team, in join order, eliminated members included. */
    public val members: List<GameParticipant> get() = game.participants.filter { it.team === this }

    /** The members still playing. */
    public val players: List<GameParticipant> get() = members.filter { it.isPlaying }

    /** The team's score; starts at zero. */
    public val score: Int get() = points.get()

    /** Adds [points], which may be negative, to the team's score and returns the new score. Any thread. */
    public fun addScore(points: Int): Int = this.points.addAndGet(points)

    override fun toString(): String = "team $id of ${game.name}"
}

/**
 * A game turned a member away, or would not do what was asked of a participant. [reason] says
 * why in a form code can branch on; [detail], when set, is the game's own words.
 */
@SculkExperimental
public class GameRefused(public val game: String, public val member: String, public val reason: Reason, public val detail: String? = null) :
    SculkFailure() {
    /** Why a game refused. */
    @SculkExperimental
    public enum class Reason(internal val text: String, internal val advice: String?) {
        FULL("it is full", "Wait for a free place, or join another game."),
        IN_PROGRESS("it is already running", "Wait for the next game, or spectate this one."),
        NOT_PERMITTED("they are not permitted to", null),
        ALREADY_JOINED("they are already in a game", "Leave that game first."),
        ENDED("it has ended", "Join another game."),
        NO_SPECTATORS("it takes no spectators", null),
        NOT_A_PLAYER("they are not one of its players", null),
        UNKNOWN_TEAM("it has no such team", null),
        TEAM_FULL("that team is full", "Pick another team."),
        TEAM_UNBALANCED("that team already has more players than the others", "Pick a smaller team."),
        CLOSED("it is closed", null),
    }

    override val message: String get() = "$game refused $member: ${detail ?: reason.text}."

    override val hint: String? get() = reason.advice
}

internal fun <T : Any> dataOf(data: ConcurrentHashMap<GameKey<*>, Any>, key: GameKey<T>): T {
    // Each key's value is made by that key's own initial(), so it has the key's type.
    @Suppress("UNCHECKED_CAST")
    return data.computeIfAbsent(key) { key.initial() } as T
}
