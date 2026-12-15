package studio.sculk.leaderboard

import studio.sculk.SculkResult
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Each period is a map for lookups and a list sorted ascending by score, tie then member for positions;
 * a position is a binary search and a write moves part of the list, which stays fast to a few hundred
 * thousand members.
 */
internal class MemoryLeaderboardStore : LeaderboardStore {
    private data class Held(val member: String, val score: Double, val tie: Long)

    private class Period {
        val scores = HashMap<String, Held>()
        val sorted = ArrayList<Held>()

        /** Holds [score] for [member]; a score that did not change keeps the tie it was reached with. */
        fun put(member: String, score: Double, tie: Long) {
            val old = scores[member]
            if (old != null && old.score == score) return
            if (old != null) sorted.removeAt(sorted.binarySearch(old, ASCENDING))
            val held = Held(member, score, tie)
            scores[member] = held
            sorted.add(-(sorted.binarySearch(held, ASCENDING) + 1), held)
        }

        fun ascendingIndex(member: String): Int? = scores[member]?.let { sorted.binarySearch(it, ASCENDING) }
    }

    private val periods = ConcurrentHashMap<Pair<String, String>, Period>()

    private inline fun <T> period(board: String, period: String, block: Period.() -> T): T {
        val held = periods.computeIfAbsent(board to period) { Period() }
        return synchronized(held) { held.block() }
    }

    override suspend fun set(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Unit> = SculkResult.success(period(board, period) { put(member, score, tieOf(order, ties, at)) })

    override suspend fun best(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double> = SculkResult.success(
        period(board, period) {
            val held = scores[member]
            if (held == null || better(score, held.score, order)) put(member, score, tieOf(order, ties, at))
            scores.getValue(member).score
        },
    )

    override suspend fun add(
        board: String,
        period: String,
        member: String,
        delta: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double> = SculkResult.success(
        period(board, period) {
            put(member, (scores[member]?.score ?: 0.0) + delta, tieOf(order, ties, at))
            scores.getValue(member).score
        },
    )

    override suspend fun score(board: String, period: String, member: String): SculkResult<Double?> =
        SculkResult.success(period(board, period) { scores[member]?.score })

    override suspend fun position(board: String, period: String, member: String, order: ScoreOrder, ties: TieOrder): SculkResult<Long?> =
        SculkResult.success(
            period(board, period) {
                ascendingIndex(member)?.let { index ->
                    if (order == ScoreOrder.LOWEST_FIRST) index.toLong() else (sorted.size - 1 - index).toLong()
                }
            },
        )

    override suspend fun range(
        board: String,
        period: String,
        order: ScoreOrder,
        ties: TieOrder,
        offset: Long,
        count: Int,
    ): SculkResult<List<StoredScore>> = SculkResult.success(
        period(board, period) {
            if (offset >= sorted.size || count <= 0) return@period emptyList()
            val start = offset.toInt()
            val end = minOf(sorted.size.toLong(), offset + count).toInt()
            val indexes = if (order == ScoreOrder.LOWEST_FIRST) (start until end) else (start until end).map { sorted.size - 1 - it }
            indexes.map { sorted[it].let { held -> StoredScore(held.member, held.score, reachedAt = reachedAtOf(order, ties, held.tie)) } }
        },
    )

    override suspend fun size(board: String, period: String): SculkResult<Long> =
        SculkResult.success(period(board, period) { scores.size.toLong() })

    override suspend fun remove(board: String, period: String, member: String): SculkResult<Boolean> = SculkResult.success(
        period(board, period) {
            val index = ascendingIndex(member) ?: return@period false
            sorted.removeAt(index)
            scores.remove(member)
            true
        },
    )

    override suspend fun clear(board: String, period: String): SculkResult<Unit> {
        periods.remove(board to period)
        return SculkResult.success(Unit)
    }

    override suspend fun clearBefore(board: String, period: String): SculkResult<Unit> {
        periods.keys.removeIf { (name, id) -> name == board && id < period }
        return SculkResult.success(Unit)
    }

    override fun supports(ties: TieOrder): Boolean = true

    override fun toString(): String = "LeaderboardStore.memory(${periods.size} periods)"

    private companion object {
        val ASCENDING: Comparator<Held> = compareBy<Held> { it.score }.thenBy { it.tie }.thenBy { it.member }

        fun better(candidate: Double, held: Double, order: ScoreOrder): Boolean =
            if (order == ScoreOrder.HIGHEST_FIRST) candidate > held else candidate < held
    }
}
