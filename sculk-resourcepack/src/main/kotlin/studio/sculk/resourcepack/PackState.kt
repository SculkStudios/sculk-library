package studio.sculk.resourcepack

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Where one offer of a pack to one client stands. An offer starts [OFFERED] and moves forward only:
 * offered, then [ACCEPTED], then [DOWNLOADED], then one terminal state. [isTerminal] states never
 * change; a new offer of the same pack is a new [PackAttempt].
 */
@SculkExperimental
public enum class PackState(public val isTerminal: Boolean, private val rank: Int) {
    /** Sent; the client has not answered. */
    OFFERED(false, 0),

    /** The client accepted the prompt, or had nothing to ask, and is downloading. */
    ACCEPTED(false, 1),

    /** Downloaded and hash-checked; the client is about to apply it. */
    DOWNLOADED(false, 2),

    /** Applied. The only terminal state in which the client shows the pack. */
    LOADED(true, 3),

    /** The player said no. Only possible straight from [OFFERED]. */
    DECLINED(true, 3),

    /** The download failed or its SHA-1 did not match. */
    FAILED_DOWNLOAD(true, 3),

    /** The client could not use the URL. */
    INVALID_URL(true, 3),

    /** Downloaded, but the client could not apply it. */
    FAILED_RELOAD(true, 3),

    /** The client dropped the pack, for instance because a newer offer replaced it. */
    DISCARDED(true, 3),

    /** This server removed the pack before the client finished with it. */
    REMOVED(true, 3),

    /** The player left, or their connection closed, before a terminal answer. */
    DISCONNECTED(true, 3),
    ;

    /**
     * The state after the client reports [next] in this state, or null when the report is out of order
     * and must be ignored: anything after a terminal state, a step backwards or sideways, a repeat, and
     * [DECLINED] once the client has accepted. A client may skip intermediate steps; a cached pack goes
     * from [OFFERED] or [ACCEPTED] straight to [LOADED].
     */
    public fun next(next: PackState): PackState? = when {
        isTerminal -> null
        next == DECLINED && this != OFFERED -> null
        next.rank <= rank -> null
        else -> next
    }
}

/**
 * One offer of [pack] to one player, followed through [PackState]. Thread-safe: statuses arrive on
 * network and player threads, and [await] may be called from any coroutine.
 */
@SculkExperimental
public interface PackAttempt {
    public val pack: PackDescriptor

    /** The current state. */
    public val state: PackState

    /** Every state this attempt has been in, oldest first, starting with [PackState.OFFERED]. */
    public val history: List<PackState>

    /**
     * Suspends until the attempt is terminal and returns that state, at once when it already is.
     * Fails with [SculkFailure.Timeout] when [timeout] passes first; the attempt itself carries on and
     * may still finish. Cancelling the caller does not touch the attempt.
     */
    public suspend fun await(timeout: Duration): SculkResult<PackState>
}

/** A [PackAttempt] its platform module drives. */
@SculkInternal
public interface TrackedAttempt : PackAttempt {
    /** Applies a status from the client or the server; false when [PackState.next] ignores it. */
    public fun advance(to: PackState): Boolean
}

/** A new attempt for [pack], for Sculk's other platform modules. */
@SculkInternal
public fun trackedAttempt(pack: PackDescriptor): TrackedAttempt = Attempt(pack)

/** The state machine shared by every [PackAttempt] implementation. */
internal class Attempt(
    override val pack: PackDescriptor,
    clock: TimeSource = TimeSource.Monotonic,
    private val onTerminal: (Attempt) -> Unit = {},
) : TrackedAttempt {
    private val offered = clock.markNow()
    private var completedAfter: Duration? = null
    private val states = ArrayList<PackState>().apply { add(PackState.OFFERED) }
    private val terminal = CompletableDeferred<PackState>()

    // For threads that may block, such as Paper's configuration threads; the deferred serves coroutines.
    private val blocking = CompletableFuture<PackState>()

    override val state: PackState get() = synchronized(this) { states.last() }

    override val history: List<PackState> get() = synchronized(this) { states.toList() }

    override fun advance(to: PackState): Boolean {
        val reached = synchronized(this) {
            val next = states.last().next(to) ?: return false
            if (next.isTerminal) completedAfter = offered.elapsedNow()
            states += next
            next
        }
        if (reached.isTerminal) {
            terminal.complete(reached)
            blocking.complete(reached)
            onTerminal(this)
        }
        return true
    }

    // A later policy may be evaluated after its deadline. Only the time of the terminal transition counts.
    private fun within(timeout: Duration): PackState? = synchronized(this) {
        completedAfter?.takeIf { it <= timeout }?.let { states.last() }
    }

    suspend fun awaitJoin(timeout: Duration): PackState? {
        val left = timeout - offered.elapsedNow()
        if (left.isPositive()) withTimeoutOrNull(left) { terminal.await() }
        return within(timeout)
    }

    fun blockJoin(timeout: Duration, connected: () -> Boolean): PackState? {
        while (true) {
            val left = timeout - offered.elapsedNow()
            if (!left.isPositive() || !connected() || block(left.inWholeMilliseconds.coerceIn(1, POLL_MILLIS)) != null) {
                return within(timeout)
            }
        }
    }

    override suspend fun await(timeout: Duration): SculkResult<PackState> {
        val reached = withTimeoutOrNull(timeout) { terminal.await() }
        return if (reached != null) {
            SculkResult.success(reached)
        } else {
            SculkFailure.Timeout(
                "Waiting for pack ${pack.id}",
                timeout,
                "The client last reported $state; slow downloads need a longer timeout.",
            )
        }
    }

    /** Blocks the calling thread, which must be one that may wait, until terminal or [millis] pass; null on timeout. */
    fun block(millis: Long): PackState? = try {
        blocking.get(millis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
    } catch (timedOut: TimeoutException) {
        null
    }

    private companion object {
        const val POLL_MILLIS = 250L
    }

    override fun toString(): String = "PackAttempt(${pack.id}, $state)"
}
