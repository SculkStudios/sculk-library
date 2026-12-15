package studio.sculk.playerdata

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * Profiles of [data] that could not be saved, with the first [reason]. When [kept] is true they stay in
 * memory and the next autosave tries again; when false, the changes of some or all of them since their
 * last save are lost, because the data was closing or, with [PlayerHandoff], another server took the
 * profile over ([ProfileOwnedElsewhere]), and [hint] says whose.
 */
@SculkExperimental
public class ProfilesNotSaved internal constructor(
    public val data: String,
    public val players: List<UUID>,
    public val reason: SculkFailure,
    public val kept: Boolean,
    private val lost: List<UUID>,
) : SculkFailure() {
    public constructor(data: String, players: List<UUID>, reason: SculkFailure, kept: Boolean) :
        this(data, players, reason, kept, if (reason is ProfileOwnedElsewhere) players else emptyList())

    override val message: String
        get() = "${players.size} '$data' profile(s) could not be saved: ${reason.describe()}"

    override val hint: String
        get() = when {
            kept -> "They stay in memory and are saved again at the next autosave."

            lost.isEmpty() -> "The server was stopping, so their changes since their last save are lost: ${players.joinToString()}."

            else -> "Another server took over, so the changes since their last save are lost, of: ${lost.joinToString()}." +
                if (lost.size < players.size) " The others stay in memory and are saved again at the next autosave." else ""
        }

    override val cause: Throwable? get() = reason.cause
}
