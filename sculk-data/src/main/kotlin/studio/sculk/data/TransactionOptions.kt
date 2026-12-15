package studio.sculk.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** How strongly concurrent transactions are kept apart, weakest first. */
@SculkExperimental
public enum class Isolation {
    /** Each statement sees what was committed before it began. */
    READ_COMMITTED,

    /** Every read sees the snapshot of the transaction's first read; MySQL and MariaDB's default. */
    REPEATABLE_READ,

    /** The outcome is that of some serial order; a transaction that would break it fails with [DatabaseFailure.Conflict]. */
    SERIALIZABLE,
}

/**
 * How [Database.transaction] runs its block.
 *
 * [isolation] null keeps the engine's default. An engine without the level asked for runs a stronger
 * one: SQLite always runs serializable. [readOnly] makes the engine refuse every write in the
 * transaction with [DatabaseFailure.QueryFailed]. [timeout] bounds the whole call, the wait for a
 * connection, retries and the waits between them included; the block is cancelled and rolled back
 * when it runs out, or never started, and the call fails with [SculkFailure.Timeout]. A statement already running is not cut short by it:
 * [DatabaseSettings.queryTimeout] bounds each statement. A commit that started always finishes and is
 * reported. [retry] runs the whole transaction again after a [DatabaseFailure.Conflict].
 *
 * Throws [IllegalArgumentException] for a [timeout] that is not positive and finite.
 */
@SculkExperimental
public class TransactionOptions(
    public val isolation: Isolation? = null,
    public val readOnly: Boolean = false,
    public val timeout: Duration? = null,
    public val retry: TransactionRetry = TransactionRetry.NONE,
) {
    init {
        require(timeout == null || (timeout.isPositive() && timeout.isFinite())) { "timeout is positive and finite or null, not $timeout." }
    }

    override fun toString(): String = "TransactionOptions(isolation=$isolation, readOnly=$readOnly, timeout=$timeout, retry=$retry)"

    @SculkExperimental
    public companion object {
        /** The engine's isolation, writes allowed, no timeout and no retry. */
        public val DEFAULT: TransactionOptions = TransactionOptions()
    }
}

/**
 * Runs a transaction again, up to [maxAttempts] runs in all, when it fails with
 * [DatabaseFailure.Conflict]: a deadlock or a serialization failure, which each engine names by its
 * own SQLState or error code ([Dialect.isConflict]); and, when [onConstraint], when it fails with
 * [DatabaseFailure.ConstraintViolated]. No other failure is retried.
 *
 * [onConstraint] fits a block that reads a row and inserts it when it is missing: two servers that
 * both find it missing both insert, one of them fails on the taken key, and its next run finds the row
 * the other committed and changes it instead. A block that can break a constraint for good, such as
 * one inserting a key the caller chose, fails the same way [maxAttempts] times.
 *
 * Each retry runs the whole block again from the start, after the rollback, so the block must be
 * safe to run more than once: everything it does in the database is rolled back, but anything else it
 * does, such as sending a message, giving an item or changing memory, happens once per run. Keep
 * such effects after the transaction returns.
 *
 * Before run `n + 1` it waits a random time between zero and `initialBackoff * 2^(n-1)`, capped at
 * [maxBackoff] ("full jitter"), so transactions that collided do not collide again in step.
 *
 * Throws [IllegalArgumentException] for fewer than one attempt, more than ten, or backoffs that are
 * negative, infinite or out of order.
 */
@SculkExperimental
public class TransactionRetry(
    public val maxAttempts: Int,
    public val initialBackoff: Duration = 20.milliseconds,
    public val maxBackoff: Duration = 1.seconds,
    public val onConstraint: Boolean = false,
) {
    // Keeps the 6.2 constructor for code compiled against it.
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(maxAttempts: Int, initialBackoff: Duration = 20.milliseconds, maxBackoff: Duration = 1.seconds) :
        this(maxAttempts, initialBackoff, maxBackoff, onConstraint = false)

    init {
        require(maxAttempts in 1..MAX_ATTEMPTS) { "maxAttempts is 1 to $MAX_ATTEMPTS, not $maxAttempts." }
        require(!initialBackoff.isNegative() && initialBackoff.isFinite()) {
            "initialBackoff is zero or more and finite, not $initialBackoff."
        }
        require(maxBackoff >= initialBackoff && maxBackoff.isFinite()) {
            "maxBackoff is finite and at least initialBackoff, not $maxBackoff."
        }
    }

    internal fun retries(result: SculkResult<*>): Boolean =
        result is DatabaseFailure.Conflict || (onConstraint && result is DatabaseFailure.ConstraintViolated)

    internal fun backoff(failedRuns: Int): Duration {
        val ceiling = initialBackoff.inWholeMilliseconds.shl((failedRuns - 1).coerceIn(0, 20)).coerceAtMost(maxBackoff.inWholeMilliseconds)
        return Random.nextLong(0, ceiling + 1).milliseconds
    }

    override fun toString(): String =
        "TransactionRetry(maxAttempts=$maxAttempts, initialBackoff=$initialBackoff, maxBackoff=$maxBackoff, onConstraint=$onConstraint)"

    @SculkExperimental
    public companion object {
        private const val MAX_ATTEMPTS = 10

        /** One run, never retried. The default: retrying is safe only for a block written for it. */
        public val NONE: TransactionRetry = TransactionRetry(1)
    }
}

/** What the engines and the fake share: the retry loop and the deadline of [TransactionOptions]. */
internal object TransactionRuns {
    /**
     * Runs [attempt] until it succeeds, fails with something other than a conflict, or runs out of
     * attempts or time. [onRetry] counts each retry.
     */
    suspend fun <R> retrying(
        database: String,
        options: TransactionOptions,
        onRetry: () -> Unit,
        attempt: suspend (deadline: TimeMark?) -> SculkResult<R>,
    ): SculkResult<R> {
        val deadline = options.timeout?.let { TimeSource.Monotonic.markNow() + it }
        var runs = 0
        while (true) {
            runs++
            val result = attempt(deadline)
            if (!options.retry.retries(result) || runs >= options.retry.maxAttempts) return result
            val pause = options.retry.backoff(runs)
            if (deadline != null && (deadline - pause).hasPassedNow()) return timeout(database, options)
            delay(pause)
            onRetry()
        }
    }

    /** The time until [deadline], zero or less once it passed, or infinite without one. */
    fun left(deadline: TimeMark?): Duration = deadline?.let { -it.elapsedNow() } ?: Duration.INFINITE

    /** [block]'s value in a [Ran], or null once [deadline] passes first, having cancelled it. */
    suspend fun <R> bounded(deadline: TimeMark?, block: suspend () -> R): Ran<R>? {
        if (deadline == null) return Ran(block())
        val left = left(deadline)
        if (!left.isPositive()) return null
        return withTimeoutOrNull(left) { Ran(block()) }
    }

    fun neverBegan(database: String, options: TransactionOptions): SculkFailure = SculkFailure.Timeout(
        "Waiting to begin a transaction on database $database",
        options.timeout ?: Duration.INFINITE,
        hint = "It never began, so nothing changed; shorten the transactions before it or raise TransactionOptions.timeout.",
    )

    fun timeout(database: String, options: TransactionOptions): SculkFailure = SculkFailure.Timeout(
        "A transaction on database $database",
        options.timeout ?: Duration.INFINITE,
        hint = "It was rolled back; shorten it or raise TransactionOptions.timeout.",
    )

    class Ran<out R>(val value: R)
}

/**
 * Waits at most [limit] for [take]: true once it took what it waits for, false without it. A caller cancelled
 * just after it took gives that back with [giveBack], as nobody else could.
 */
internal suspend fun withinOrNot(limit: Duration, take: suspend () -> Unit, giveBack: () -> Unit): Boolean {
    var taken = false
    try {
        withTimeoutOrNull(limit) {
            take()
            taken = true
        }
    } catch (cancelled: CancellationException) {
        if (taken) giveBack()
        throw cancelled
    }
    return taken
}
