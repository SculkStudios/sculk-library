package studio.sculk.packet

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.Style
import studio.sculk.annotation.SculkExperimental

// Scoreboard packets change only the client's copy; they are sent, never decoded (ADR-0039). A client
// told to create an objective or team it already has disconnects, so remove a name before creating it again.

/** How a score's number shows: hidden, in a style, or replaced by fixed text. Clients before 1.20.3 show the plain number. */
@SculkExperimental
public sealed interface ScoreFormat {
    /** No number. */
    @SculkExperimental
    public data object Blank : ScoreFormat

    /** The number, drawn in [style]. */
    @SculkExperimental
    public data class Styled(public val style: Style) : ScoreFormat

    /** [text] instead of the number. */
    @SculkExperimental
    public data class Fixed(public val text: Component) : ScoreFormat
}

/** Where the client shows an objective. */
@SculkExperimental
public enum class ScoreboardSlot {
    /** Beside names in the tab list. */
    LIST,

    /** The sidebar. */
    SIDEBAR,

    /** Under every player's name. */
    BELOW_NAME,
}

/**
 * Objective [name] is created, retitled or removed on the client. Removing it also empties every
 * slot it showed in. [format], from the objective, applies to scores that carry none.
 */
@SculkExperimental
public data class ScoreboardObjective(
    public val name: String,
    public val action: Action,
    public val title: Component = Component.empty(),
    public val format: ScoreFormat? = null,
) : ClientboundPacket {
    init {
        require(name.isNotEmpty()) { "An objective needs a name." }
    }

    override val type: PacketType<ScoreboardObjective> get() = PacketType.SCOREBOARD_OBJECTIVE

    /** What happens to the objective. */
    @SculkExperimental
    public enum class Action { CREATE, REMOVE, UPDATE }
}

/** [objective] shows in [slot]; null empties the slot. */
@SculkExperimental
public data class DisplayObjective(public val slot: ScoreboardSlot, public val objective: String?) : ClientboundPacket {
    override val type: PacketType<DisplayObjective> get() = PacketType.DISPLAY_OBJECTIVE
}

/**
 * [owner]'s score in [objective] is [value]. In the sidebar, [display] shows in place of the owner,
 * and [format], when set, in place of the number.
 */
@SculkExperimental
public data class ScoreboardScore(
    public val owner: String,
    public val objective: String,
    public val value: Int,
    public val display: Component? = null,
    public val format: ScoreFormat? = null,
) : ClientboundPacket {
    init {
        require(owner.isNotEmpty() && objective.isNotEmpty()) { "A score needs an owner and an objective." }
    }

    override val type: PacketType<ScoreboardScore> get() = PacketType.SCOREBOARD_SCORE
}

/** [owner]'s score is removed from [objective], or from every objective when it is null. */
@SculkExperimental
public data class ResetScore(public val owner: String, public val objective: String?) : ClientboundPacket {
    override val type: PacketType<ResetScore> get() = PacketType.RESET_SCORE
}

/**
 * Team [name] on the client: created with [prefix], [suffix] and [entries], updated, removed, or
 * given or relieved of [entries]. An entry is a player name or another score owner, and belongs to
 * one team at a time on the client. A team made here has no colour; it shows its members' names
 * unless [nameTagVisible] is false, and they push and are pushed unless [collides] is false.
 */
@SculkExperimental
public data class ScoreboardTeam(
    public val name: String,
    public val action: Action,
    public val prefix: Component = Component.empty(),
    public val suffix: Component = Component.empty(),
    public val entries: List<String> = emptyList(),
    public val nameTagVisible: Boolean = true,
    public val collides: Boolean = true,
) : ClientboundPacket {
    init {
        require(name.isNotEmpty()) { "A team needs a name." }
        require(entries.isNotEmpty() || (action != Action.ADD_ENTRIES && action != Action.REMOVE_ENTRIES)) {
            "Adding or removing entries needs at least one."
        }
    }

    override val type: PacketType<ScoreboardTeam> get() = PacketType.SCOREBOARD_TEAM

    /** What happens to the team; [CREATE] and [UPDATE] carry the prefix, suffix, name tag visibility and collision. */
    @SculkExperimental
    public enum class Action { CREATE, REMOVE, UPDATE, ADD_ENTRIES, REMOVE_ENTRIES }
}
