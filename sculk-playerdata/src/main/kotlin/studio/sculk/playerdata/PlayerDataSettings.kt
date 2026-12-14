package studio.sculk.playerdata

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * How [PlayerData] loads, keeps and saves profiles.
 *
 * - [name] names the data in logs, failures and its login preload; one plugin gives each of its
 *   player datas a different one.
 * - [loadTimeout] bounds the load of one profile. A login waits for it and is refused with
 *   [kickMessage] past it, or when the load fails: a player never plays on a default that would
 *   replace their saved profile at the next save. With [handoff], a player whose profile is still held
 *   by the server they left joins first and is disconnected with [kickMessage] when it has not arrived
 *   [loadTimeout] after the join.
 * - [autosaveEvery] is how often changed profiles are saved while their players play.
 * - [unloadAfter] is how long a saved profile stays in memory once nobody holds it, so a quick rejoin
 *   or a second offline read needs no store round trip. With [handoff], a profile leaves memory as soon
 *   as nobody holds it and it is saved, so the next server can take it.
 * - [closeTimeout] bounds how long closing waits for the last saves.
 * - [handoff], when set, makes the data safe for servers that share its store and move players between
 *   them, as [PlayerHandoff] describes. Null keeps it for one server.
 *
 * Durations are positive and finite, and [name] is not blank; anything else throws
 * [IllegalArgumentException].
 */
@SculkExperimental
public class PlayerDataSettings(
    public val name: String,
    public val loadTimeout: Duration = 5.seconds,
    public val kickMessage: Component = DEFAULT_KICK_MESSAGE,
    public val autosaveEvery: Duration = 5.minutes,
    public val unloadAfter: Duration = 1.minutes,
    public val closeTimeout: Duration = 10.seconds,
    public val handoff: PlayerHandoff? = null,
) {
    init {
        require(name.isNotBlank()) { "Player data needs a name for its logs and failures." }
        requirePositive("loadTimeout", loadTimeout)
        requirePositive("autosaveEvery", autosaveEvery)
        requirePositive("unloadAfter", unloadAfter)
        requirePositive("closeTimeout", closeTimeout)
    }

    override fun toString(): String =
        "PlayerDataSettings($name, loadTimeout=$loadTimeout, autosaveEvery=$autosaveEvery, unloadAfter=$unloadAfter, " +
            "closeTimeout=$closeTimeout, handoff=$handoff)"

    private fun requirePositive(field: String, duration: Duration) {
        require(duration.isPositive() && duration.isFinite()) { "$field is a positive, finite duration, not $duration" }
    }

    @SculkExperimental
    public companion object {
        /** What a player whose profile did not load sees: plain, with no detail of what failed. */
        public val DEFAULT_KICK_MESSAGE: Component = Component.text("We could not load your data. Please try again in a moment.")
    }
}
