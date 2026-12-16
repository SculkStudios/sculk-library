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
 * - [savesAtOnce] is how many players' profiles an autosave, [PlayerData.saveAll] and closing write at the
 *   same time; one player's saves never overlap. Null lets the store decide: up to four for a SQL store that
 *   knows its database, and never more than half its connections, so logins keep theirs; one for every other
 *   store and for SQLite. A number set here is still held to the connections that database has.
 * - [handoff], when set, makes the data safe for servers that share its store and move players between
 *   them, as [PlayerHandoff] describes. Null keeps it for one server.
 *
 * Durations are positive and finite, [savesAtOnce] is at least one, and [name] is not blank; anything else throws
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
    public val savesAtOnce: Int? = null,
) {
    // Keeps the 6.3 constructor for code compiled against it.
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        name: String,
        loadTimeout: Duration = 5.seconds,
        kickMessage: Component = DEFAULT_KICK_MESSAGE,
        autosaveEvery: Duration = 5.minutes,
        unloadAfter: Duration = 1.minutes,
        closeTimeout: Duration = 10.seconds,
        handoff: PlayerHandoff? = null,
    ) : this(name, loadTimeout, kickMessage, autosaveEvery, unloadAfter, closeTimeout, handoff, savesAtOnce = null)

    init {
        require(name.isNotBlank()) { "Player data needs a name for its logs and failures." }
        requirePositive("loadTimeout", loadTimeout)
        requirePositive("autosaveEvery", autosaveEvery)
        requirePositive("unloadAfter", unloadAfter)
        requirePositive("closeTimeout", closeTimeout)
        require(savesAtOnce == null || savesAtOnce >= 1) {
            "savesAtOnce is at least 1, or null for what the store allows, not $savesAtOnce."
        }
    }

    override fun toString(): String =
        "PlayerDataSettings($name, loadTimeout=$loadTimeout, autosaveEvery=$autosaveEvery, unloadAfter=$unloadAfter, " +
            "closeTimeout=$closeTimeout, handoff=$handoff, savesAtOnce=$savesAtOnce)"

    private fun requirePositive(field: String, duration: Duration) {
        require(duration.isPositive() && duration.isFinite()) { "$field is a positive, finite duration, not $duration" }
    }

    @SculkExperimental
    public companion object {
        /** What a player whose profile did not load sees: plain, with no detail of what failed. */
        public val DEFAULT_KICK_MESSAGE: Component = Component.text("We could not load your data. Please try again in a moment.")
    }
}
