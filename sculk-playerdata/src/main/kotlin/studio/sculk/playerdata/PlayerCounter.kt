package studio.sculk.playerdata

import kotlinx.serialization.builtins.serializer
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.Field

/**
 * A `Long` property of a profile that many writers add to, such as votes or points, kept in its own
 * [column] of a [PlayerStore.rows] table. [get] reads it from a profile and [set] returns a profile
 * with it changed: `PlayerCounter("votes", Voter::votes) { voter, votes -> voter.copy(votes = votes) }`.
 *
 * [PlayerData.increment] adds to it in the database, `votes = votes + 1`, from any server, whether the
 * player is online anywhere or not. A save of the profile writes a counter as the change made to it
 * since its last load or save, never as a value, so it cannot undo an increment made meanwhile, and the
 * live copy takes in the increments made elsewhere at each save. A counter changed with [PlayerData.update]
 * still works: `update` adds or subtracts, and the save applies the difference.
 *
 * Throws [IllegalArgumentException] when [column] is not a plain identifier.
 */
@SculkExperimental
public class PlayerCounter<T : Any>(public val column: String, public val get: (T) -> Long, public val set: (T, Long) -> T) {
    init {
        require(COLUMN.matches(column)) { "A counter column is a plain identifier, not '$column'." }
    }

    internal val field: Field<Long> = Field(column, Long.serializer())

    /** [profile] with [delta] added to this counter. */
    internal fun add(profile: T, delta: Long): T = if (delta == 0L) profile else set(profile, get(profile) + delta)

    override fun toString(): String = "PlayerCounter($column)"

    private companion object {
        val COLUMN = Regex("""[A-Za-z_][A-Za-z0-9_]{0,62}""")
    }
}
