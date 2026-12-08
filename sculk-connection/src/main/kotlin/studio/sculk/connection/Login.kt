package studio.sculk.connection

import net.kyori.adventure.text.Component
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.net.InetAddress
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What a login gate decides for one attempt. */
@SculkExperimental
public sealed interface LoginDecision {
    /** Lets the attempt go on to the next gate, and in once every gate allowed it. */
    @SculkExperimental
    public data object Allow : LoginDecision

    /** Refuses the attempt with [reason], shown on the client's disconnect screen. */
    @SculkExperimental
    public class Deny(public val reason: Component) : LoginDecision {
        override fun toString(): String = "Deny($reason)"
    }
}

/**
 * Data loaded for a player while they log in, under a name, with what to do when it is no longer
 * needed. [release] runs exactly once per loaded value: when the player leaves, when a later gate
 * refuses them, or when they never finish joining. It runs on whichever thread observed that, so
 * it must be quick and thread-safe (save asynchronously, drop a cache entry).
 */
@SculkExperimental
public class PreloadKey<T : Any>(public val name: String, public val release: (T) -> Unit = {}) {
    override fun toString(): String = "PreloadKey($name)"
}

/**
 * One login, as gates see it, before the player exists in the world. Every value except [playerId]
 * and [name] is what the connection reports; with offline mode or a misconfigured proxy even those
 * are the client's claim.
 */
@SculkExperimental
public interface LoginAttempt {
    public val playerId: UUID
    public val name: String
    public val address: InetAddress?

    /** The host name the client connected to, when it sent one. */
    public val virtualHost: String?

    /** True when the client arrived by a transfer packet, so its cookies may carry a token from the sender. */
    public val transferred: Boolean

    /** The value [key] preloaded for this attempt, or null when it has none (not loaded or failed with [OnFailure.Allow]). */
    public fun <T : Any> preloaded(key: PreloadKey<T>): T?

    /**
     * The client's cookie under [key], read during login. Fails with `UnsupportedCapability` where the
     * platform cannot read cookies before join (Paper before 1.21.7, Velocity's login).
     */
    public suspend fun <T : Any> readCookie(key: CookieKey<T>): SculkResult<T?>
}

/**
 * Decides who may log in, and loads their data before they join, off every server thread. For each
 * attempt every preload runs at once, each bounded by its own timeout; then the gates run in the
 * order they were added, and the first [LoginDecision.Deny] refuses the attempt. A gate sees what
 * the preloads loaded. A refused attempt releases what was loaded for it at once.
 *
 * The login waits while this runs: the client shows "Logging in" and no server thread is held.
 * Context: [studio.sculk.execution.ExecutionContext.Async] for gates and preloads.
 */
@SculkExperimental
public interface LoginGates {
    /**
     * Adds a gate named [name] (used in logs). A gate that throws or runs past [timeout] is handled by
     * [onFailure], which by default refuses the player with a plain message.
     */
    public fun gate(
        name: String,
        timeout: Duration = DEFAULT_TIMEOUT,
        onFailure: OnFailure = OnFailure.deny,
        check: suspend (LoginAttempt) -> LoginDecision,
    ): SculkHandle

    /**
     * Loads [key]'s value for every attempt. The value is held until the player leaves, then
     * [PreloadKey.release]d; read it with [preloaded] once they joined. A load that throws or runs past
     * [timeout] is handled by [onFailure]; when that allows the player in, [preloaded] is null for them.
     */
    public fun <T : Any> preload(
        key: PreloadKey<T>,
        timeout: Duration = DEFAULT_TIMEOUT,
        onFailure: OnFailure = OnFailure.deny,
        load: suspend (LoginAttempt) -> T,
    ): SculkHandle

    /** What [key] loaded for [playerId], while they are connected; null otherwise. */
    public fun <T : Any> preloaded(playerId: UUID, key: PreloadKey<T>): T?

    @SculkExperimental
    public companion object {
        public val DEFAULT_TIMEOUT: Duration = 5.seconds
    }
}
