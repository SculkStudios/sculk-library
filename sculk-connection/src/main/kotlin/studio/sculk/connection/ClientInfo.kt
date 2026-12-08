package studio.sculk.connection

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.Locale
import java.util.UUID

/** Which chat messages the client shows. */
@SculkExperimental
public enum class ChatVisibility { FULL, SYSTEM_ONLY, HIDDEN, UNKNOWN }

/** The hand the player chose as their main hand. */
@SculkExperimental
public enum class MainHand { LEFT, RIGHT }

/** How many particles the client draws. */
@SculkExperimental
public enum class ParticleLevel { ALL, DECREASED, MINIMAL }

/**
 * What a client told the server about itself in its settings, read when asked. Every value is what
 * the client claims and can be anything a modified client sends: use it to adapt what is shown,
 * never to decide what a player may do.
 */
@SculkExperimental
public data class ClientInfo(
    public val locale: Locale,
    /** The render distance the client asked for, in chunks. */
    public val viewDistance: Int,
    public val chatVisibility: ChatVisibility,
    public val chatColours: Boolean,
    public val mainHand: MainHand,
    public val particles: ParticleLevel,
    public val textFiltering: Boolean,
    public val allowsServerListing: Boolean,
    /** The brand the client announced (`vanilla`, `fabric`), or null before it has sent one. */
    public val brand: String?,
)

/**
 * Client facts of connected players, and their changes. Context: [info] from any thread;
 * [onChange] handlers run on the thread the platform reports the change on (the player's own on
 * Paper, a proxy thread on Velocity) and must not block.
 */
@SculkExperimental
public interface ClientInfos {
    /** What the client of [playerId] last reported, or null when they are not connected. */
    public fun info(playerId: UUID): ClientInfo?

    /** Calls [handler] with the new facts each time a client changes its settings. */
    public fun onChange(handler: (playerId: UUID, info: ClientInfo) -> Unit): SculkHandle
}
