@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.audience.Audience
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Who may press a callback click, how often and for how long.
 *
 * [uses] counts presses by anyone allowed, across every copy of the text; [lifetime] runs from
 * creation. [player] limits the click to one player: anyone else's press is refused, even with the
 * click's id in hand, so a click shown to one player is safe to put in a message others can see.
 * [permission] is checked when the click is pressed, not when it is shown.
 */
@SculkExperimental
public class CallbackOptions(
    public val uses: Int = 1,
    public val lifetime: Duration = 5.minutes,
    public val player: UUID? = null,
    public val permission: String? = null,
) {
    init {
        require(uses >= 1) { "A callback needs at least one use, not $uses." }
        require(lifetime.isPositive() && lifetime <= MAX_LIFETIME) {
            "A callback lives more than zero and at most $MAX_LIFETIME, not $lifetime."
        }
    }

    @SculkExperimental
    public companion object {
        /** Longest a callback may live: Paper keeps 1.21.4's fallback callbacks, and the plugin's classes, until then. */
        public val MAX_LIFETIME: Duration = 60.minutes
    }
}

/** One accepted press of a callback click. On Paper [audience] is the `Player` who clicked. */
@SculkExperimental
public class ClickContext(
    public val player: UUID,
    public val audience: Audience,
    /** Which press this is, from 1. */
    public val use: Int,
)

/** What became of a press. Only [RAN] ran the callback. */
@SculkExperimental
public enum class ClickOutcome {
    RAN,

    /** No live callback has the id: never created here, closed, or its scope closed. */
    UNKNOWN,
    EXPIRED,
    USED_UP,

    /** The click belongs to another player. */
    WRONG_PLAYER,
    NO_PERMISSION,
}

/** A callback click; closing it makes every later press [ClickOutcome.UNKNOWN]. */
@SculkExperimental
public interface CallbackClick : SculkHandle {
    /** The click to put on text with `onClick` or [TextActions.tags]. */
    public val action: TextAction

    /** Presses left; zero once used up or closed. */
    public val remainingUses: Int

    /** Whether a press could still run it: not closed, not expired, not used up. */
    public val isActive: Boolean
}

/**
 * Clicks that run Kotlin code for the player who clicks. Each callback is owned by a [ResourceScope]
 * and ends when it closes, so a disabled plugin leaves nothing reachable behind; it also ends when its
 * uses run out or its lifetime passes. A press is checked on arrival against the callback's options;
 * a refused press runs nothing and costs no use. Implemented on Paper by `sculk-chat`'s
 * `PaperClickCallbacks`; `FakeClickCallbacks` in the test kit presses clicks without a server.
 */
@SculkExperimental
public interface ClickCallbacks {
    /** Where callbacks belong unless [register] names another scope: the plugin's own. */
    public val scope: ResourceScope

    /**
     * A click that runs [action] for whoever presses it, as [options] allow, on that player's own
     * thread on Paper, Folia and Canvas, until [scope] closes. Thread-safe.
     */
    public fun register(
        options: CallbackOptions = CallbackOptions(),
        scope: ResourceScope = this.scope,
        action: (ClickContext) -> Unit,
    ): CallbackClick
}

/**
 * The live callbacks of one [ClickCallbacks], shared by every implementation so the server and the
 * fake refuse exactly the same presses.
 */
@SculkInternal
public class CallbackRegistry(
    private val nanoTime: () -> Long,
    /** The platform's click for callback id `id`, as `Any` because Adventure 5 made the type generic. */
    private val clickFor: (id: String, options: CallbackOptions) -> Any,
) {
    private val live = ConcurrentHashMap<String, Entry>()
    private val lastPurge = AtomicLong(nanoTime())

    /** How many callbacks are live, including expired ones not yet purged. */
    public val size: Int get() = live.size

    /** A new callback that runs [action] until [options] expire it or [scope] closes. */
    public fun create(scope: ResourceScope, options: CallbackOptions, action: (ClickContext) -> Unit): CallbackClick {
        purge()
        val id = UUID.randomUUID().toString().replace("-", "")
        val entry =
            Entry(id, options, action, nanoTime() + options.lifetime.inWholeNanoseconds, TextAction.callback(id, clickFor(id, options)))
        live[id] = entry
        // The scope's close removes the entry; closing the entry first releases it from the scope.
        val registration = scope.onClose { entry.close() }
        entry.registration = registration
        return entry
    }

    /**
     * Checks a press of callback [id] by [player] and, when accepted, hands the callback to [dispatch]
     * to run where the platform wants it. [hasPermission] is asked only when the callback names one.
     */
    public fun press(
        id: String,
        player: UUID,
        audience: Audience,
        hasPermission: (String) -> Boolean,
        dispatch: (() -> Unit) -> Unit,
    ): ClickOutcome {
        val entry = live[id] ?: return ClickOutcome.UNKNOWN
        if (nanoTime() - entry.expiresAt > 0) {
            entry.close()
            return ClickOutcome.EXPIRED
        }
        entry.options.player?.let { if (it != player) return ClickOutcome.WRONG_PLAYER }
        entry.options.permission?.let { if (!hasPermission(it)) return ClickOutcome.NO_PERMISSION }
        val use = entry.take() ?: return ClickOutcome.USED_UP
        dispatch { entry.run(ClickContext(player, audience, use)) }
        return ClickOutcome.RAN
    }

    /** Ends every callback, as closing all their scopes would. */
    public fun clear() {
        live.values.toList().forEach { it.close() }
    }

    private fun purge() {
        val now = nanoTime()
        val last = lastPurge.get()
        if (now - last < PURGE_NANOS || !lastPurge.compareAndSet(last, now)) return
        live.values.filter { now - it.expiresAt > 0 }.forEach { it.close() }
    }

    private inner class Entry(
        val id: String,
        val options: CallbackOptions,
        val run: (ClickContext) -> Unit,
        val expiresAt: Long,
        override val action: TextAction,
    ) : CallbackClick {
        @Volatile var registration: SculkHandle? = null
        private var used = 0
        private var closed = false

        override val remainingUses: Int get() = synchronized(this) { if (closed) 0 else options.uses - used }

        override val isActive: Boolean get() = remainingUses > 0 && nanoTime() - expiresAt <= 0

        /** The number of this use, or null when none is left. */
        fun take(): Int? = synchronized(this) {
            if (closed || used >= options.uses) return null
            used++
            if (used == options.uses) closeLocked()
            used
        }

        override fun close() {
            synchronized(this) { closeLocked() }
            registration?.close()
        }

        private fun closeLocked() {
            closed = true
            live.remove(id, this)
        }
    }

    private companion object {
        val PURGE_NANOS: Long = 30_000_000_000L
    }
}
