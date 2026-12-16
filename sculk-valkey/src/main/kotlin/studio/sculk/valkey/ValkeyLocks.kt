package studio.sculk.valkey

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import java.security.SecureRandom
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Locks shared by every server on one Valkey, each a key `lock:name` under [keys]' prefix holding a
 * random token only its holder knows. A lock is taken with `SET NX PX` for a lease, renewed every
 * third of the lease while held, and released by deleting the key only while it still holds the
 * holder's token, so a holder whose lease ran out never releases its successor's lock.
 *
 * What it guarantees: on one Valkey node, at most one holder at a time among holders whose leases
 * have not run out, and a lock whose holder crashed is free again after at most its lease. What it
 * does not: it is not Redlock and does not survive a failover, since a replica may not have the key
 * yet; and it does not fence. A holder paused past its lease (a long garbage collection, a network
 * outage) can still act while another server holds the lock. A renewal that finds the token gone,
 * or no renewal confirmed within one lease, marks the lock lost; [withLock] then cancels its block.
 * Guard the write that matters in the store it changes too, such as a database `update` with a
 * condition, when two writers would do harm.
 *
 * Renewals run in [renewContext], `Dispatchers.Default` unless a test gives its own dispatcher, and
 * [clock] times leases; a test pairs both with its virtual time and `FakeValkey`.
 */
@SculkExperimental
public class ValkeyLocks(
    private val keys: ValkeyKeys,
    private val clock: SculkClock = SculkClock.SYSTEM,
    private val renewContext: CoroutineContext = Dispatchers.Default,
) {
    // Releases started by ValkeyLock.close outlive the caller's stack; each ends within the connection's command timeout.
    private val releasing = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()

    /**
     * Takes the lock named [name] for [lease] when it is free, or returns null at once when another
     * holder has it or when Valkey answered only after the lease had run out. The returned lock is
     * owned by [scope]: it is renewed in the background until released, closed or lost, and released
     * when the scope closes. Losing it is reported to the scope's [SculkScope.failures].
     *
     * Throws [IllegalArgumentException] for an empty [name] or a [lease] under [MIN_LEASE] or
     * infinite, and [IllegalStateException] when [scope] is closed. Fails as [ValkeyKeys] commands do.
     */
    public suspend fun tryLock(name: String, lease: Duration, scope: SculkScope): SculkResult<ValkeyLock?> {
        check(!scope.isClosed) { "Scope '${scope.name}' is closed; a lock taken in it would never be released." }
        return when (val taken = attempt(name, lease)) {
            is SculkFailure -> taken
            is SculkResult.Success -> SculkResult.success(taken.value?.also { lock -> hold(lock, scope) })
        }
    }

    /**
     * [tryLock], trying again until the lock is free or [wait] has passed; fails with
     * [SculkFailure.Timeout] when it stayed taken. Throws as [tryLock] does, and for a negative or
     * infinite [wait].
     */
    public suspend fun lock(name: String, lease: Duration, wait: Duration, scope: SculkScope): SculkResult<ValkeyLock> {
        check(!scope.isClosed) { "Scope '${scope.name}' is closed; a lock taken in it would never be released." }
        return when (val taken = acquire(name, lease, wait)) {
            is SculkFailure -> taken
            is SculkResult.Success -> SculkResult.success(taken.value.also { lock -> hold(lock, scope) })
        }
    }

    /**
     * Runs [block] while holding the lock named [name], waiting up to [wait] for it, renewing it
     * while [block] runs and releasing it when [block] ends, however it ends. Returns what [block]
     * returns; fails with [SculkFailure.Timeout] when the lock stayed taken for [wait], and with
     * [SculkFailure.OperationFailed] when the lock was lost while [block] ran, which cancels [block];
     * a block that ended before the loss was noticed fails the same way, though its work is done.
     * What [block] throws reaches the caller after the lock is released. Throws as [lock] does.
     */
    public suspend fun <R> withLock(name: String, lease: Duration, wait: Duration, block: suspend () -> R): SculkResult<R> {
        val lock = when (val taken = acquire(name, lease, wait)) {
            is SculkFailure -> return taken
            is SculkResult.Success -> taken.value
        }
        var ranOut = false
        var released: SculkResult<Boolean>? = null
        val result = try {
            val value = coroutineScope {
                val held = this
                val watchdog = launch(renewContext) { lock.renewWhileHeld { held.cancel(LockLost(name)) } }
                try {
                    block()
                } finally {
                    watchdog.cancel()
                }
            }
            ranOut = lock.leaseLeft() <= 0
            SculkResult.success(value)
        } catch (cancelled: CancellationException) {
            // The block was cancelled because the lock was lost, not because the caller was.
            if (!lock.wasLost || !currentCoroutineContext().isActive) throw cancelled
            lock.lostFailure()
        } finally {
            released = withContext(NonCancellable) { lock.release() }
        }
        // Nothing left to delete means the key expired or changed hands before the block ended.
        val gone = (released as? SculkResult.Success)?.value == false
        return if (result is SculkResult.Success && (ranOut || gone)) lock.lostFailure() else result
    }

    private suspend fun acquire(name: String, lease: Duration, wait: Duration): SculkResult<ValkeyLock> {
        require(!wait.isNegative() && wait.isFinite()) { "A wait is zero or more and finite, not $wait." }
        val deadline = clock.monotonicNanos() + wait.inWholeNanoseconds
        while (true) {
            when (val taken = attempt(name, lease)) {
                is SculkFailure -> return taken
                is SculkResult.Success -> taken.value?.let { return SculkResult.success(it) }
            }
            val left = deadline - clock.monotonicNanos()
            if (left <= 0) {
                return SculkFailure.Timeout(
                    "Waiting for the Valkey lock $name",
                    wait,
                    hint = "Another server held it throughout; a holder that crashed frees it after its lease.",
                )
            }
            delay(minOf(RETRY + Random.nextLong(RETRY_JITTER.inWholeMilliseconds).milliseconds, left.nanoseconds))
        }
    }

    private suspend fun attempt(name: String, lease: Duration): SculkResult<ValkeyLock?> {
        require(name.isNotEmpty()) { "A lock name is not empty." }
        require(lease >= MIN_LEASE && lease.isFinite()) { "A lease is at least $MIN_LEASE and finite, not $lease." }
        val token = HexFormat.of().formatHex(ByteArray(TOKEN_BYTES).also(random::nextBytes))
        val key = "lock:$name"
        // Timed from before the request, so the lease is never thought to last longer than it does.
        val sentAt = clock.monotonicNanos()
        val claimed = try {
            keys.setIfAbsent(key, token, lease)
        } catch (cancelled: CancellationException) {
            abandon(key, token)?.let(cancelled::addSuppressed)
            throw cancelled
        }
        return when (claimed) {
            is SculkFailure -> claimed.also { abandon(key, token) }

            is SculkResult.Success -> {
                val lock = if (claimed.value) ValkeyLock(name, lease, keys, clock, releasing, key, token, sentAt) else null
                // An answer later than the lease is a claim that has already run out, and another holder may be at work.
                SculkResult.success(lock?.takeIf { it.leaseLeft() > 0 }.also { if (it == null && lock != null) abandon(key, token) })
            }
        }
    }

    /**
     * Deletes [key] while it holds [token]: a claim that failed or was cancelled may still have set it,
     * and nothing else could free it before its lease ran out. Best effort, bounded by the command
     * timeout; a failed delete is ignored and the lease frees the key. Returns what the delete threw.
     */
    private suspend fun abandon(key: String, token: String): Throwable? =
        withContext(NonCancellable) { runCatching { keys.compareAndDelete(key, token) } }.exceptionOrNull()

    private fun hold(lock: ValkeyLock, scope: SculkScope) {
        scope.resources.own(lock)
        lock.owner = scope
        lock.watchdog = scope.launch(renewContext) {
            lock.renewWhileHeld {
                scope.failures.report(lock.lostFailure())
                scope.resources.release(lock)
            }
        }
    }

    @SculkExperimental
    public companion object {
        /** The shortest lease accepted: renewals every third of it must have time to reach Valkey. */
        public val MIN_LEASE: Duration = 1.seconds

        private const val TOKEN_BYTES = 16
        private val RETRY = 100.milliseconds
        private val RETRY_JITTER = 50.milliseconds
    }
}

/**
 * A lock this server holds through [ValkeyLocks], until [release], [close], its scope closing, or
 * its loss; [isHeld] reads false from then on. Closing releases in the background; a lock that is
 * never released expires after its [lease].
 */
@SculkExperimental
public class ValkeyLock internal constructor(
    /** The name the lock was taken under. */
    public val name: String,
    /** How long the lock lasts without a renewal. */
    public val lease: Duration,
    private val keys: ValkeyKeys,
    private val clock: SculkClock,
    private val releasing: CoroutineScope,
    private val key: String,
    private val token: String,
    @Volatile private var confirmedAt: Long,
) : SculkHandle {
    private val state = AtomicReference(State.HELD)

    @Volatile
    internal var watchdog: Job? = null

    @Volatile
    internal var owner: SculkScope? = null

    /**
     * Whether this server still holds the lock, as far as it knows: false once released, closed or
     * lost. A holder paused past its lease may read true for a lock that already expired; see
     * [ValkeyLocks] on fencing.
     */
    public val isHeld: Boolean get() = state.get() == State.HELD

    // Valkey keeps the key for whole milliseconds, so a fraction of one is not counted on.
    private val leaseNanos = lease.inWholeMilliseconds.milliseconds.inWholeNanoseconds

    /** The nanoseconds before the last confirmed lease runs out; zero or less once it has. */
    internal fun leaseLeft(): Long = leaseNanos - (clock.monotonicNanos() - confirmedAt)

    internal val wasLost: Boolean get() = state.get() == State.LOST

    /**
     * Releases the lock, and returns true when it still held it then; false when it had already
     * expired, gone to another holder or been released. Fails as [ValkeyKeys] commands do, and the
     * lock then expires after its lease.
     */
    public suspend fun release(): SculkResult<Boolean> {
        val previous = state.getAndSet(State.RELEASED)
        watchdog?.cancel()
        owner?.resources?.release(this)
        if (previous == State.RELEASED) return SculkResult.success(false)
        return keys.compareAndDelete(key, token)
    }

    override fun close() {
        if (state.get() == State.RELEASED) return
        watchdog?.cancel()
        releasing.launch { release() }
    }

    /** Renews the lease every third of it until the lock is no longer held; runs [lost] once when it was lost. */
    internal suspend fun renewWhileHeld(lost: () -> Unit) {
        while (isHeld) {
            delay(minOf(lease / RENEWALS_PER_LEASE, leaseLeft().nanoseconds))
            val sentAt = clock.monotonicNanos()
            val left = leaseLeft()
            // No renewal confirmed within a lease: Valkey has let the key expire, whatever it answers now, so no answer
            // is waited for longer than the lease lasts.
            val renewed = left > 0 &&
                when (val answer = withTimeoutOrNull(left.nanoseconds) { keys.compareAndExpire(key, token, lease) }) {
                    null -> false

                    // An answer that came after the lease it renews ran out confirms nothing this lock can rely on.
                    is SculkResult.Success -> (answer.value && leaseLeft() > 0).also { if (it) confirmedAt = sentAt }

                    is SculkFailure -> leaseLeft() > 0
                }
            if (!renewed && state.compareAndSet(State.HELD, State.LOST)) {
                lost()
                return
            }
        }
    }

    internal fun lostFailure(): SculkFailure = SculkFailure.OperationFailed(
        "hold the Valkey lock $name",
        IllegalStateException("The Valkey lock $name was lost."),
        hint = "Its lease ran out before a renewal reached Valkey, or another holder took it.",
    )

    override fun toString(): String = "ValkeyLock($name, ${state.get().name.lowercase()})"

    private enum class State { HELD, RELEASED, LOST }

    private companion object {
        const val RENEWALS_PER_LEASE = 3
    }
}

/** Cancels a [ValkeyLocks.withLock] block whose lock was lost. */
private class LockLost(name: String) : CancellationException("The Valkey lock $name was lost.")
