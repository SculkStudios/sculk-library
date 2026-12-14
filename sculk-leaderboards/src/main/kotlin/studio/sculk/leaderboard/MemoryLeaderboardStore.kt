package studio.sculk.leaderboard

import studio.sculk.SculkResult
import java.util.concurrent.ConcurrentHashMap

/**
 * Each period is a map for lookups and a list sorted ascending by score then member for positions; a
 * position is a binary search and a write moves part of the list, which stays fast to a few hundred
 * thousand members.
 */
internal class MemoryLeaderboardStore : LeaderboardStore {
    private class Period {
        val scores = HashMap<String, Double>()
        val sorted = ArrayList<StoredScore>()

        fun put(member: String, score: Double) {
            scores.put(member, score)?.let { old -> sorted.removeAt(sorted.binarySearch(StoredScore(member, old), ASCENDING)) }
            sorted.add(-(sorted.binarySearch(StoredScore(member, score), ASCENDING) + 1), StoredScore(member, score))
        }

        fun ascendingIndex(member: String): Int? = scores[member]?.let { sorted.binarySearch(StoredScore(member, it), ASCENDING) }
    }

    private val periods = ConcurrentHashMap<Pair<String, String>, Period>()

    private inline fun <T> period(board: String, period: String, block: Period.() -> T): T {
        val held = periods.computeIfAbsent(board to period) { Period() }
        return synchronized(held) { held.block() }
    }

    override suspend fun set(board: String, period: String, member: String, score: Double): SculkResult<Unit> =
        SculkResult.success(period(board, period) { put(member, score) })

    override suspend fun best(board: String, period: String, member: String, score: Double, order: ScoreOrder): SculkResult<Double> =
        SculkResult.success(
            period(board, period) {
                val held = scores[member]
                if (held == null || better(score, held, order)) put(member, score)
                scores.getValue(member)
            },
        )

    override suspend fun add(board: String, period: String, member: String, delta: Double): SculkResult<Double> = SculkResult.success(
        period(board, period) {
            put(member, (scores[member] ?: 0.0) + delta)
            scores.getValue(member)
        },
    )

    override suspend fun score(board: String, period: String, member: String): SculkResult<Double?> =
        SculkResult.success(period(board, period) { scores[member] })

    override suspend fun position(board: String, period: String, member: String, order: ScoreOrder): SculkResult<Long?> =
        SculkResult.success(
            period(board, period) {
                ascendingIndex(member)?.let { index ->
                    if (order == ScoreOrder.LOWEST_FIRST) index.toLong() else (sorted.size - 1 - index).toLong()
                }
            },
        )

    override suspend fun range(board: String, period: String, order: ScoreOrder, offset: Long, count: Int): SculkResult<List<StoredScore>> =
        SculkResult.success(
            period(board, period) {
                if (offset >= sorted.size || count <= 0) return@period emptyList()
                val start = offset.toInt()
                val end = minOf(sorted.size.toLong(), offset + count).toInt()
                if (order == ScoreOrder.LOWEST_FIRST) {
                    sorted.subList(start, end).toList()
                } else {
                    (start until end).map { sorted[sorted.size - 1 - it] }
                }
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

    override fun toString(): String = "LeaderboardStore.memory(${periods.size} periods)"

    companion object {
        val ASCENDING: Comparator<StoredScore> = compareBy<StoredScore> { it.score }.thenBy { it.member }

        fun better(candidate: Double, held: Double, order: ScoreOrder): Boolean =
            if (order == ScoreOrder.HIGHEST_FIRST) candidate > held else candidate < held
    }
}
