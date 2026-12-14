package studio.sculk.leaderboard

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.placeholder.SculkPlaceholder
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * A board's placeholders, from [register]: for each position `n` up to [positions],
 * `<namespace_board_n_name>` and `<namespace_board_n_score>` (`<top_kills_1_name>`), read from the board's
 * snapshot and redrawn when a refresh changes it; and, when the board was given a way to find a
 * viewer's key, `<namespace_board_rank>` and `<namespace_board_score>` for the player viewing. `board`
 * and `score` may be renamed at [register]. A position the board has not filled shows as nothing.
 *
 * Every placeholder belongs to the registry's scope; [close] unregisters them sooner.
 */
@SculkExperimental
public class LeaderboardPlaceholders internal constructor(
    /** The plugin's part of each tag: `top` in `<top_kills_1_name>`. */
    public val namespace: String,
    /** The middle of each tag: the board's name unless [register] was given another. */
    public val board: String,
    /** How many positions have tags. */
    public val positions: Int,
    /** The last part of each score tag: `score` unless [register] was given another. */
    public val scoreName: String,
    private val registered: List<SculkPlaceholder<*>>,
    private val listener: SculkHandle,
) : SculkHandle {
    /** The tag name of position [position]'s name, without brackets: `top_kills_1_name`. */
    public fun nameTag(position: Int): String = "${namespace}_${board}_${checked(position)}_name"

    /** The tag name of position [position]'s score, without brackets: `top_kills_1_score`. */
    public fun scoreTag(position: Int): String = "${namespace}_${board}_${checked(position)}_$scoreName"

    /**
     * One template per position from [template], with `<rank>` written as the position and `<name>`
     * and `<score>` as that position's tags: hologram lines that redraw themselves, as in
     * `lines("top", placeholders.lines())` in a `sculk-scenes` spec.
     */
    public fun lines(template: String = LeaderboardSnapshot.DEFAULT_LINE): List<String> = (1..positions).map { position ->
        // Only the position and tag names this class built go into the template, never a value.
        template.replace("<rank>", position.toString())
            .replace("<name>", "<${nameTag(position)}>")
            .replace("<score>", "<${scoreTag(position)}>")
    }

    private fun checked(position: Int): Int =
        position.also { require(it in 1..positions) { "Positions run from 1 to $positions, not $it." } }

    override fun close() {
        listener.close()
        registered.forEach(SculkPlaceholder<*>::close)
    }

    override fun toString(): String = "LeaderboardPlaceholders(${namespace}_$board, $positions positions)"

    @SculkExperimental
    public companion object {
        /**
         * Registers [board]'s placeholders in [registry] under [namespace]. [score] writes a score,
         * such as `Amounts.DEFAULT::compact`. [playerKey] turns a viewing player's UUID into the board's
         * key, `{ it }` for a board of players; with it, the viewer's rank and score load in the async
         * context, refreshed as often as the board's snapshot. Throws [IllegalArgumentException] when
         * [positions] is not from 1 to the board's snapshot size, and [IllegalStateException] when a tag
         * is already registered. [tag] and [scoreName] rename the middle and the score part of the tags,
         * so `namespace = "votes"`, `tag = "top_daily"`, `scoreName = "votes"` gives `<votes_top_daily_1_votes>`.
         */
        public fun <K : Any> register(
            registry: PlaceholderRegistry,
            board: Leaderboard<K>,
            namespace: String = "top",
            positions: Int = board.settings.snapshotSize,
            score: (Double) -> String = Leaderboard.Companion::formatScore,
            playerKey: ((UUID) -> K?)? = null,
            tag: String = board.settings.name,
            scoreName: String = "score",
        ): LeaderboardPlaceholders {
            val size = board.settings.snapshotSize
            require(positions in 1..size) { "positions is from 1 to the board's snapshot size, $size, not $positions." }
            val name = tag
            val placeholders = mutableListOf<SculkPlaceholder<*>>()
            try {
                for (position in 1..positions) {
                    placeholders += registry.global<String>("$namespace:${name}_${position}_name", Refresh.UntilInvalidated) {
                        board.snapshot.let { snapshot -> snapshot.entry(position)?.let(snapshot::nameOf) }
                    }
                    placeholders += registry.global<String>("$namespace:${name}_${position}_$scoreName", Refresh.UntilInvalidated) {
                        board.snapshot.entry(position)?.let { score(it.score) }
                    }
                }
                if (playerKey != null) {
                    val every = Refresh.Every(board.settings.refreshEvery ?: 30.seconds)
                    placeholders += registry.audienceAsync<Long>("$namespace:${name}_rank", every) {
                        uniqueId?.let(playerKey)?.let { board.rank(it).getOrThrow() }
                    }
                    placeholders += registry.audienceAsync<String>("$namespace:${name}_$scoreName", every) {
                        uniqueId?.let(playerKey)?.let { key -> board.score(key).getOrThrow()?.let(score) }
                    }
                }
            } catch (failure: RuntimeException) {
                placeholders.forEach(SculkPlaceholder<*>::close)
                throw failure
            }
            val listener = board.onRefresh { placeholders.forEach(SculkPlaceholder<*>::invalidate) }
            return LeaderboardPlaceholders(namespace, name, positions, scoreName, placeholders, listener)
        }
    }
}
