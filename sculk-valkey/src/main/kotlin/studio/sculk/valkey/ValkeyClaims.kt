package studio.sculk.valkey

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.security.SecureRandom
import java.util.HexFormat
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Claims on keys of [keys] that every server on one Valkey races for, such as the one server that
 * pays a vote several servers received. A claim stores a token unique to the attempt along with
 * [holder], the name of this server, so a claimant whose answer was lost still recognises its own
 * write: of every claimant racing for one key while it is set, exactly one gets [ClaimOutcome.Won],
 * retries included.
 *
 * What it guarantees: a caller that acts only on [ClaimOutcome.Won] acts at most once per key for as
 * long as the claim lives. [ClaimOutcome.Unavailable] and a cancelled [claim] are never a win; the
 * claim deletes its token where it may have landed, so it does not block a later claim, and when that
 * delete fails too the key reads as held by [holder] until its time to live runs out. What it does
 * not: on one Valkey node, nothing here survives a restart without persistence or a failover to a
 * replica that had not received the key, so keep what must never happen twice, such as a payment,
 * behind a database row as well.
 *
 * [clock] times [claim]'s hold; a test pairs it with its virtual time and `FakeValkey`.
 */
@SculkExperimental
public class ValkeyClaims(
    private val keys: ValkeyKeys,
    /** Who claims, such as this server's name; [ClaimOutcome.HeldBy] reports it to the other claimants. */
    public val holder: String,
    private val clock: SculkClock = SculkClock.SYSTEM,
) {
    init {
        require(holder.isNotBlank() && holder.length <= MAX_HOLDER) { "A holder is 1 to $MAX_HOLDER characters, not '$holder'." }
    }

    private val random = SecureRandom()

    /**
     * Claims [key] for [ttl], or until released when [ttl] is null. While Valkey fails, tries again
     * with a growing pause until [hold] has passed, then answers [ClaimOutcome.Unavailable]; with no
     * [hold], one failure is enough. Each try may itself take up to the connection's command timeout.
     *
     * Throws [IllegalArgumentException] for a [ttl] under one millisecond or infinite, or a negative or
     * infinite [hold]. A key [ValkeyKeys] refuses is [ClaimOutcome.Unavailable] at once.
     */
    public suspend fun claim(key: String, ttl: Duration?, hold: Duration = Duration.ZERO): ClaimOutcome {
        ttl?.let(KeyRules::millis)
        require(!hold.isNegative() && hold.isFinite()) { "A hold is zero or more and finite, not $hold." }
        val token = HexFormat.of().formatHex(ByteArray(TOKEN_BYTES).also(random::nextBytes))
        val value = "$token:$holder"
        val deadline = clock.monotonicNanos() + hold.inWholeNanoseconds
        var pause = FIRST_RETRY
        try {
            while (true) {
                val failure = when (val attempt = attempt(key, value, ttl)) {
                    is SculkResult.Success -> attempt.value?.let { return it } ?: continue
                    is SculkFailure -> attempt
                }
                val left = (deadline - clock.monotonicNanos()).nanoseconds
                if (failure is SculkFailure.InvalidInput || !left.isPositive()) {
                    abandon(key, value)
                    return ClaimOutcome.Unavailable(key, failure)
                }
                delay(minOf(pause, left))
                pause = minOf(pause * 2, MAX_RETRY)
            }
        } catch (cancelled: CancellationException) {
            abandon(key, value)?.let(cancelled::addSuppressed)
            throw cancelled
        }
    }

    /**
     * Gives [claim] back, only while the key still holds that claim's token, and returns whether it
     * did; false once it expired or was released. Fails as [ValkeyKeys] commands do, and the claim then
     * lives out its time to live.
     */
    public suspend fun release(claim: ClaimOutcome.Won): SculkResult<Boolean> = keys.compareAndDelete(claim.key, claim.token)

    /** The outcome, or null when the key expired between the claim and the read, so it is tried again at once. */
    private suspend fun attempt(key: String, value: String, ttl: Duration?): SculkResult<ClaimOutcome?> {
        val set = when (val claimed = keys.setIfAbsent(key, value, ttl)) {
            is SculkFailure -> return claimed
            is SculkResult.Success -> claimed.value
        }
        if (set) return SculkResult.success(ClaimOutcome.Won(key, value))
        return when (val held = keys.find(key)) {
            is SculkFailure -> held

            is SculkResult.Success -> SculkResult.success(
                when (val current = held.value) {
                    null -> null
                    value -> ClaimOutcome.Won(key, value)
                    else -> ClaimOutcome.HeldBy(key, holderOf(current))
                },
            )
        }
    }

    /** Deletes [key] while it holds [value]: a claim that failed or was cancelled may still have set it. Best effort. */
    private suspend fun abandon(key: String, value: String): Throwable? =
        withContext(NonCancellable) { runCatching { keys.compareAndDelete(key, value) } }.exceptionOrNull()

    override fun toString(): String = "ValkeyClaims(${keys.prefix}, $holder)"

    @SculkExperimental
    public companion object {
        /** The longest holder name accepted, in characters. */
        public const val MAX_HOLDER: Int = 256

        private const val TOKEN_BYTES = 16
        private const val TOKEN_CHARS = TOKEN_BYTES * 2
        private val FIRST_RETRY = 250.milliseconds
        private val MAX_RETRY = 4.seconds
        private val HEX = Regex("[0-9a-f]{$TOKEN_CHARS}")

        /** The holder a claim's value names, or null for a value no claim wrote. */
        internal fun holderOf(value: String): String? {
            if (value.length <= TOKEN_CHARS + 1 || value[TOKEN_CHARS] != ':') return null
            if (!HEX.matches(value.substring(0, TOKEN_CHARS))) return null
            return value.substring(TOKEN_CHARS + 1)
        }
    }
}

/** What [ValkeyClaims.claim] found. */
@SculkExperimental
public sealed interface ClaimOutcome {
    /** The key claimed. */
    public val key: String

    /** This call holds the claim, whether its first try set it or a retry found its own token there. */
    @SculkExperimental
    public class Won internal constructor(override val key: String, internal val token: String) : ClaimOutcome {
        override fun toString(): String = "Won($key)"
    }

    /** Another claim holds the key; [holder] names it, or is null when the value was not written by a claim. */
    @SculkExperimental
    public class HeldBy internal constructor(override val key: String, public val holder: String?) : ClaimOutcome {
        override fun toString(): String = "HeldBy($key, $holder)"
    }

    /**
     * Valkey did not answer through the hold, so whether another server holds the key is unknown, and
     * this call holds nothing: act as if it lost, and settle it once Valkey answers again.
     */
    @SculkExperimental
    public class Unavailable internal constructor(override val key: String, public val failure: SculkFailure) : ClaimOutcome {
        override fun toString(): String = "Unavailable($key, ${failure.message})"
    }
}
