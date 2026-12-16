package studio.sculk.leaderboard

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.flatMap
import studio.sculk.map
import studio.sculk.time.SculkClock
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class StoreBackedLeaderboard<K : Any>(
    private val scope: SculkScope?,
    override val settings: LeaderboardSettings,
    private val store: LeaderboardStore,
    private val keys: LeaderboardKey<K>,
    private val names: (suspend (K) -> String?)?,
    private val clock: SculkClock,
    private val onFailure: FailureReporter,
) : Leaderboard<K> {
    private val board = settings.name

    init {
        require(store.supports(settings.ties)) {
            "$store cannot rank equal scores by TieOrder.${settings.ties}, which board '$board' asks for; " +
                "use TieOrder.KEY, or a store that ranks by time."
        }
    }
    private val closed = AtomicBoolean()
    private val current = AtomicReference<LeaderboardSnapshot<K>>(LeaderboardSnapshot(emptyList(), emptyMap(), "", Instant.EPOCH))
    private val listeners = CopyOnWriteArrayList<(LeaderboardSnapshot<K>) -> Unit>()
    private val lastPeriod = AtomicReference<String?>(null)

    @Volatile
    private var job: Job? = null

    override val snapshot: LeaderboardSnapshot<K> get() = current.get()

    fun start() {
        val owner = scope ?: return
        owner.resources.own(this)
        val every = settings.refreshEvery ?: return
        job = owner.launch(owner.execution.dispatcher(ExecutionContext.Async)) {
            var failing = false
            while (isActive) {
                when (val result = refresh()) {
                    is SculkResult.Success -> failing = false

                    // One report per outage, not one per attempt.
                    is SculkFailure -> if (!failing && result !is SculkFailure.Closed) {
                        failing = true
                        onFailure.report(result)
                    }
                }
                delay(every)
            }
        }
    }

    /** The current period's id; on a new period, the periods older than the kept ones are cleared first. */
    private suspend fun period(now: Instant = clock.now()): SculkResult<String> {
        if (closed.get()) return SculkFailure.Closed("Leaderboard '$board'")
        val id = settings.period.id(now)
        if (settings.period != LeaderboardPeriod.AllTime && lastPeriod.getAndSet(id) != id) {
            val oldestKept = settings.period.id(now, settings.keepPeriods - 1)
            store.clearBefore(board, oldestKept).let { if (it is SculkFailure) return it }
        }
        return SculkResult.success(id)
    }

    private fun member(key: K): String = keys.encode(key)

    private fun requireFinite(score: Double) {
        require(score.isFinite()) { "A leaderboard score is finite, not $score." }
    }

    override suspend fun record(key: K, score: Double): SculkResult<Unit> {
        requireFinite(score)
        return period().flatMap { store.set(board, it, member(key), score, settings.order, settings.ties, clock.now()) }
    }

    override suspend fun recordBest(key: K, score: Double): SculkResult<Double> {
        requireFinite(score)
        return period().flatMap { store.best(board, it, member(key), score, settings.order, settings.ties, clock.now()) }
    }

    override suspend fun add(key: K, delta: Double): SculkResult<Double> {
        requireFinite(delta)
        return period().flatMap { store.add(board, it, member(key), delta, settings.order, settings.ties, clock.now()) }
    }

    override suspend fun score(key: K): SculkResult<Double?> = period().flatMap { store.score(board, it, member(key)) }

    override suspend fun rank(key: K): SculkResult<Long?> =
        period().flatMap { store.position(board, it, member(key), settings.order, settings.ties) }.map { it?.plus(1) }

    override suspend fun entry(key: K): SculkResult<LeaderboardEntry<K>?> = period().flatMap { id ->
        ranked(id, member(key)).map { ranked -> ranked?.let { LeaderboardEntry(it.position + 1, key, it.score) } }
    }

    private suspend fun ranked(period: String, member: String): SculkResult<RankedScore?> {
        if (store is ScoreLookup) return store.ranked(board, period, member, settings.order, settings.ties)
        return store.position(board, period, member, settings.order, settings.ties).flatMap { position ->
            if (position == null) return@flatMap SculkResult.success(null)
            store.score(board, period, member).map { score -> score?.let { RankedScore(position, it) } }
        }
    }

    override suspend fun top(count: Int): SculkResult<List<LeaderboardEntry<K>>> = page(1, count)

    override suspend fun top(count: Int, back: Int): SculkResult<List<LeaderboardEntry<K>>> {
        require(count >= 0) { "A page holds zero or more entries, not $count." }
        require(back >= 0) { "back counts periods before the current one, so it is zero or more, not $back." }
        require(back == 0 || settings.period != LeaderboardPeriod.AllTime) { "Board '$board' is all-time, so it has no earlier period." }
        require(back < settings.keepPeriods) {
            "Board '$board' keeps its last ${settings.keepPeriods} periods, so back is 0 to ${settings.keepPeriods - 1}, not $back."
        }
        val now = clock.now()
        // The current period first, so a board rolling over clears what it no longer keeps before the read.
        return period(now).flatMap { read(settings.period.id(now, back), 0, count) }
    }

    override suspend fun page(rank: Long, count: Int): SculkResult<List<LeaderboardEntry<K>>> {
        require(rank >= 1) { "Ranks count from 1, not $rank." }
        require(count >= 0) { "A page holds zero or more entries, not $count." }
        return period().flatMap { id -> read(id, rank - 1, count) }
    }

    override suspend fun around(key: K, count: Int): SculkResult<List<LeaderboardEntry<K>>> {
        require(count >= 0) { "count is zero or more, not $count." }
        return period().flatMap { id ->
            store.position(board, id, member(key), settings.order, settings.ties).flatMap { position ->
                if (position == null) return@flatMap SculkResult.success(emptyList())
                val first = maxOf(0L, position - count)
                read(id, first, (position - first + count + 1).toInt())
            }
        }
    }

    private suspend fun read(period: String, offset: Long, count: Int): SculkResult<List<LeaderboardEntry<K>>> =
        store.range(board, period, settings.order, settings.ties, offset, count).map { scores ->
            scores.mapIndexedNotNull { index, stored ->
                keys.decode(stored.member)?.let { key ->
                    LeaderboardEntry(offset + index + 1, key, stored.score, stored.name, stored.reachedAt)
                }
            }
        }

    override suspend fun size(): SculkResult<Long> = period().flatMap { store.size(board, it) }

    override suspend fun remove(key: K): SculkResult<Boolean> = period().flatMap { store.remove(board, it, member(key)) }

    override suspend fun reset(): SculkResult<Unit> = period().flatMap { store.clear(board, it) }

    override fun nextReset(): Instant? = settings.period.next(clock.now())

    override suspend fun refresh(): SculkResult<LeaderboardSnapshot<K>> = period().flatMap { id ->
        read(id, 0, settings.snapshotSize).map { entries ->
            val named = HashMap<K, String>()
            entries.forEach { entry -> (entry.name ?: names?.invoke(entry.key))?.let { named[entry.key] = it } }
            val next = LeaderboardSnapshot(entries, named, id, clock.now())
            val previous = current.getAndSet(next)
            if (previous.entries != next.entries || previous.names != next.names) listeners.forEach { notify(it, next) }
            next
        }
    }

    // A listener that throws is reported and the others still hear of the snapshot.
    private fun notify(listener: (LeaderboardSnapshot<K>) -> Unit, snapshot: LeaderboardSnapshot<K>) {
        try {
            listener(snapshot)
        } catch (failure: Exception) {
            onFailure.report(SculkFailure.OperationFailed("tell a listener that leaderboard '$board' refreshed", failure))
        }
    }

    override fun onRefresh(listener: (LeaderboardSnapshot<K>) -> Unit): SculkHandle {
        listeners += listener
        return SculkHandle.once { listeners -= listener }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        job?.cancel()
        listeners.clear()
        scope?.resources?.release(this)
    }

    override fun toString(): String = "Leaderboard($board, $store)"
}
