package studio.sculk.command

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.time.SculkClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.DurationUnit

/**
 * Behaviour around an executor: checks that may stop it, state that spans runs. Middleware runs
 * outermost first, in the executor's context, and calls `proceed` at most once to continue; a second
 * call throws [IllegalStateException], so a buggy middleware cannot run the executor twice.
 */
@SculkStable
public fun interface CommandMiddleware {
    public suspend fun intercept(context: CommandContext, proceed: suspend () -> Unit)
}

/**
 * Lets each sender run the command once per [duration], counted from the moment a run starts, so a
 * run that fails, throws or is cancelled after a side effect still holds the sender off; a second run
 * while one is still going is refused as well, unless it outlasts [duration]. Senders are told apart
 * by unique id, and senders without one, such as the console or a command block, by kind and name, so
 * command blocks that share a name share a cooldown. A refused sender is told
 * [CommandMessages.cooldown] from the context's messages, and windows are measured on its clock.
 *
 * Anti-spam, not entitlement: with the default store the windows live in this server's memory, are
 * lost on restart and are not shared with other servers. A once-a-day reward or anything worth
 * duplicating is recorded in the plugin's own data, or in a [CooldownStore] that persists.
 */
@SculkStable
@OptIn(SculkExperimental::class)
public class Cooldown @SculkExperimental constructor(public val duration: Duration, private val store: CooldownStore) :
    CommandMiddleware {
    /** A cooldown whose windows live in this server's memory. */
    public constructor(duration: Duration) : this(duration, MemoryCooldownStore())

    init {
        require(duration.isPositive() && duration.isFinite()) { "A cooldown must be positive and finite, but was $duration." }
    }

    /** Senders currently held: cooling down and not yet swept. */
    internal val trackedSenders: Int get() = (store as? MemoryCooldownStore)?.size ?: 0

    override suspend fun intercept(context: CommandContext, proceed: suspend () -> Unit) {
        val remaining = store.start(senderKey(context.source), duration, context.clock)
        if (remaining != null) {
            context.reply(context.messages.cooldown, "remaining" to readable(remaining))
            return
        }
        proceed()
    }
}

/**
 * Where [Cooldown] keeps its windows. The default keeps them in memory; a store that persists or is
 * shared between servers makes a cooldown hold across restarts and the network. Implementations are
 * thread-safe and [start] is atomic per key.
 */
@SculkExperimental
public interface CooldownStore {
    /**
     * Starts a window of [duration] for [key] unless one is running; null when it started, otherwise
     * the time left on the running one. [clock] is the command registry's and the window is measured
     * on it: its monotonic reading for a store in memory, its wall clock for one that outlives the process.
     */
    public suspend fun start(key: String, duration: Duration, clock: SculkClock): Duration?
}

/** Windows in this server's memory, on the caller's monotonic time; expired ones are swept as new runs arrive. */
@OptIn(SculkExperimental::class)
internal class MemoryCooldownStore : CooldownStore {
    private val windows = ConcurrentHashMap<String, Long>()
    private val sweeper = Sweeper()

    val size: Int get() = windows.size

    override suspend fun start(key: String, duration: Duration, clock: SculkClock): Duration? {
        val now = clock.monotonicNanos()
        sweeper.sweep(windows, now, duration.inWholeNanoseconds) { now - it >= 0 }
        val until = now + duration.inWholeNanoseconds
        var holding: Long? = null
        windows.compute(key) { _, current -> if (current != null && now - current < 0) current.also { holding = it } else until }
        return holding?.let { (it - now).nanoseconds }
    }
}

/**
 * Asks the sender to run the command a second time within [window] before it proceeds. For
 * commands that delete or reset something. Senders are told apart as [Cooldown] tells them apart.
 * The request is [CommandMessages.confirm] from the context's messages, and the window is measured
 * on its clock.
 */
@SculkStable
public class Confirmation(public val window: Duration) : CommandMiddleware {
    private val pending = ConcurrentHashMap<String, Pair<String, Long>>()
    private val sweeper = Sweeper()

    init {
        require(window.isPositive() && window.isFinite()) { "A confirmation window must be positive and finite, but was $window." }
    }

    /** Senders with a request still waiting and not yet swept. */
    internal val trackedSenders: Int get() = pending.size

    override suspend fun intercept(context: CommandContext, proceed: suspend () -> Unit) {
        val key = senderKey(context.source)
        val now = context.clock.monotonicNanos()
        sweeper.sweep(pending, now, window.inWholeNanoseconds) { now - it.second >= 0 }
        var confirmed = false
        // One step per sender: two requests racing must not both take the pending one and both leave a new one.
        pending.compute(key) { _, waiting ->
            confirmed = waiting != null && waiting.first == context.input && now - waiting.second < 0
            if (confirmed) null else context.input to now + window.inWholeNanoseconds
        }
        if (confirmed) {
            proceed()
            return
        }
        context.reply(context.messages.confirm, "window" to readable(window))
    }
}

internal fun senderKey(source: CommandSource): String = source.uniqueId?.toString() ?: "${source.kind}:${source.name}"

/**
 * Drops expired entries at most once per period, counted from the first reading it sees, so senders
 * who never come back do not stay in memory; an entry outlives its expiry by at most one period.
 */
private class Sweeper {
    // Unset until the first reading: the clock is the caller's, so there is no start time to take at construction.
    private val lastSweep = AtomicLong(UNSET)

    fun <V : Any> sweep(entries: ConcurrentHashMap<String, V>, now: Long, period: Long, expired: (V) -> Boolean) {
        val last = lastSweep.get()
        if (last == UNSET) {
            lastSweep.compareAndSet(UNSET, now)
            return
        }
        if (now - last < period || !lastSweep.compareAndSet(last, now)) return
        // Removes only the value it tested, so an entry replaced meanwhile survives.
        entries.values.removeIf { expired(it) }
    }

    private companion object {
        const val UNSET = Long.MIN_VALUE
    }
}

/** Rounded up to whole seconds, so "0s" is never shown while the wait is still running. */
internal fun readable(duration: Duration): String {
    val seconds = duration.toDouble(DurationUnit.SECONDS).let { kotlin.math.ceil(it).toLong() }.coerceAtLeast(1)
    val hours = seconds / 3_600
    val minutes = seconds % 3_600 / 60
    val rest = seconds % 60
    return buildString {
        if (hours > 0) append(hours).append('h')
        if (minutes > 0) append(minutes).append('m')
        if (rest > 0 || isEmpty()) append(rest).append('s')
    }
}
