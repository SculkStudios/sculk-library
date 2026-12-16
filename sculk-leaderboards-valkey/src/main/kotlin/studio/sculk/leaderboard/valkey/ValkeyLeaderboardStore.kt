package studio.sculk.leaderboard.valkey

import io.lettuce.core.ZAddArgs
import io.lettuce.core.ZRange
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.codec.StringCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.leaderboard.LeaderboardStore
import studio.sculk.leaderboard.ScoreOrder
import studio.sculk.leaderboard.StoredScore
import studio.sculk.leaderboard.TieOrder
import studio.sculk.map
import studio.sculk.valkey.ValkeyConnection
import studio.sculk.valkey.requireKeyPrefix
import java.time.Instant
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * Scores in Valkey (or Redis 6.2 and later), shared by every server connected to it: each board period
 * is a sorted set under `<prefix>:scores:<board>:<period>`, ranked by Valkey itself, and
 * `<prefix>:periods:<board>`, a set, lists a board's periods so old ones can be cleared. Opens one connection
 * on [valkey], owned by [scope]: it closes with the scope at the latest. Fails with
 * [SculkFailure.Closed] when [valkey] is closed and with [SculkFailure.OperationFailed] when Valkey
 * cannot be reached. Ranks equal scores by [TieOrder.KEY] only, as sorted sets do: a board asking for another
 * tie order refuses to open. Throws [IllegalArgumentException] when [prefix] is not letters, digits and `:`,
 * `_`, `.` or `-`, and [IllegalStateException] when [scope] is closed.
 */
@SculkExperimental
public suspend fun LeaderboardStore.Companion.valkey(
    scope: SculkScope,
    valkey: ValkeyConnection,
    prefix: String = "sculk:leaderboard",
): SculkResult<LeaderboardStore> {
    val keys = ValkeyLeaderboardKeys(prefix)
    check(!scope.isClosed) { "Scope '${scope.name}' is closed; a store opened in it would never close." }
    if (valkey.isClosed) return SculkFailure.Closed("The Valkey connection")
    var opened: StatefulRedisConnection<String, String>? = null
    return try {
        // Lettuce connects synchronously; Dispatchers.IO keeps that off the caller's thread. The connection is noted
        // inside the block: a cancelled withContext drops what its block returned.
        val connection = withContext(Dispatchers.IO) { valkey.client.connect(StringCodec.UTF8).also { opened = it } }
        SculkResult.success(scope.resources.own(ValkeyLeaderboardStore(valkey, connection, keys)))
    } catch (cancelled: CancellationException) {
        opened?.close()
        throw cancelled
    } catch (error: Exception) {
        opened?.close()
        SculkFailure.OperationFailed("connect to Valkey for leaderboards", error)
    }
}

internal class ValkeyLeaderboardStore(
    private val valkey: ValkeyConnection,
    private val connection: StatefulRedisConnection<String, String>,
    private val keys: ValkeyLeaderboardKeys,
) : LeaderboardStore,
    SculkHandle {
    private val commands = connection.async()
    private val closed = AtomicBoolean()

    private fun scores(board: String, period: String): String = keys.scores(board, period)

    private fun periods(board: String): String = keys.periods(board)

    private suspend fun <T> command(operation: String, ties: TieOrder = TieOrder.KEY, block: suspend () -> T): SculkResult<T> {
        if (closed.get() || valkey.isClosed) return SculkFailure.Closed("The Valkey leaderboard store")
        // A sorted set orders equal scores by member alone; a time encoded into the score would lose precision.
        if (ties != TieOrder.KEY) {
            return SculkFailure.UnsupportedCapability(
                "Ranking equal scores by TieOrder.$ties in Valkey",
                "a sorted set ranks equal scores by member only",
                hint = "Use TieOrder.KEY with Valkey, or a memory or SQL store.",
            )
        }
        return try {
            SculkResult.success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (timedOut: TimeoutException) {
            SculkFailure.Timeout("Valkey leaderboard command '$operation'", valkey.settings.commandTimeout)
        } catch (error: Exception) {
            SculkFailure.OperationFailed("run '$operation' on Valkey for a leaderboard", error)
        }
    }

    // A period is listed before its first score, so clearBefore never misses one that holds scores.
    private suspend fun listed(board: String, period: String) {
        valkey.await(commands.sadd(periods(board), period))
    }

    override suspend fun set(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Unit> = command("ZADD", ties) {
        listed(board, period)
        valkey.await(commands.zadd(scores(board, period), score, member))
    }.map { }

    override suspend fun best(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double> = command("ZADD GT/LT", ties) {
        listed(board, period)
        val only = if (order == ScoreOrder.HIGHEST_FIRST) ZAddArgs().gt() else ZAddArgs().lt()
        valkey.await(commands.zadd(scores(board, period), only, score, member))
        valkey.await(commands.zscore(scores(board, period), member)) ?: score
    }

    override suspend fun add(
        board: String,
        period: String,
        member: String,
        delta: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double> = command("ZINCRBY", ties) {
        listed(board, period)
        valkey.await(commands.zincrby(scores(board, period), delta, member))
    }

    override suspend fun score(board: String, period: String, member: String): SculkResult<Double?> = command("ZSCORE") {
        valkey.await(commands.zscore(scores(board, period), member))
    }

    override suspend fun position(board: String, period: String, member: String, order: ScoreOrder, ties: TieOrder): SculkResult<Long?> =
        command("ZRANK", ties) {
            val key = scores(board, period)
            valkey.await(if (order == ScoreOrder.HIGHEST_FIRST) commands.zrevrank(key, member) else commands.zrank(key, member))
        }

    override suspend fun range(
        board: String,
        period: String,
        order: ScoreOrder,
        ties: TieOrder,
        offset: Long,
        count: Int,
    ): SculkResult<List<StoredScore>> {
        require(offset >= 0 && count >= 0) { "offset and count are zero or more, not $offset and $count." }
        if (count == 0) return SculkResult.success(emptyList())
        return command("ZRANGE", ties) {
            val key = scores(board, period)
            val indexes = ZRange.byIndex(offset, offset + count - 1)
            val scored = valkey.await(commands.zrangeWithScores(key, if (order == ScoreOrder.HIGHEST_FIRST) indexes.rev() else indexes))
            scored.filter { it.hasValue() }.map { StoredScore(it.value, it.score) }
        }
    }

    override suspend fun size(board: String, period: String): SculkResult<Long> = command("ZCARD") {
        valkey.await(commands.zcard(scores(board, period)))
    }

    override suspend fun remove(board: String, period: String, member: String): SculkResult<Boolean> = command("ZREM") {
        valkey.await(commands.zrem(scores(board, period), member)) > 0
    }

    override suspend fun clear(board: String, period: String): SculkResult<Unit> = command("DEL") {
        valkey.await(commands.del(scores(board, period)))
    }.map { }

    override suspend fun clearBefore(board: String, period: String): SculkResult<Unit> = command("SMEMBERS") {
        // A board holds a handful of periods, the kept ones and any not yet cleared, so they are filtered here.
        val older = valkey.await(commands.smembers(periods(board))).filter { it < period }
        if (older.isNotEmpty()) {
            valkey.await(commands.del(*older.map { scores(board, it) }.toTypedArray()))
            valkey.await(commands.srem(periods(board), *older.toTypedArray()))
        }
    }.map { }

    override fun close() {
        if (closed.compareAndSet(false, true)) connection.closeAsync()
    }

    override fun toString(): String = "ValkeyLeaderboardStore(${keys.prefix}, $valkey)"
}

/**
 * Where a board's data lives under [prefix]. Board names and period ids hold no `:`, so under one prefix
 * a scores key and a periods key never collide.
 */
internal class ValkeyLeaderboardKeys(val prefix: String) {
    init {
        requireKeyPrefix(prefix)
    }

    fun scores(board: String, period: String): String = "$prefix:scores:$board:$period"

    fun periods(board: String): String = "$prefix:periods:$board"
}
