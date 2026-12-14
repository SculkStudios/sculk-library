package studio.sculk.playerdata

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * Profiles of [data] that could not be saved, with the first [reason]. When [kept] is true they stay in
 * memory and the next autosave tries again; when false, the data was closing and their changes since
 * their last save are lost.
 */
@SculkExperimental
public class ProfilesNotSaved(
    public val data: String,
    public val players: List<UUID>,
    public val reason: SculkFailure,
    public val kept: Boolean,
) : SculkFailure() {
    override val message: String
        get() = "${players.size} '$data' profile(s) could not be saved: ${reason.describe()}"

    override val hint: String
        get() = if (kept) {
            "They stay in memory and are saved again at the next autosave."
        } else {
            "The server was stopping, so their changes since their last save are lost: ${players.joinToString()}."
        }

    override val cause: Throwable? get() = reason.cause
}
