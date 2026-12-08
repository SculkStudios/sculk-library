package studio.sculk.connection

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import net.kyori.adventure.text.Component
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.runtime.SculkLog
import studio.sculk.time.SculkClock
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** A login as a platform reports it to [LoginPipeline]. */
@SculkInternal
public interface LoginConnection {
    public val playerId: UUID
    public val name: String
    public val address: InetAddress?
    public val virtualHost: String?
    public val transferred: Boolean

    /** The raw cookie bytes under [key], null for none, or the platform's refusal. */
    public suspend fun readCookie(key: String): SculkResult<ByteArray?>
}

/**
 * The login pipeline every platform shares: preloads at once, then gates in order, each guarded by
 * its timeout and failure policy, and the values held per player until [closed] or [sweep] releases
 * them. The platform calls [admit] for each login, [joined] when the player is in, and [closed] when
 * the connection ends at any stage.
 */
@SculkInternal
public class LoginPipeline(
    /** Owns every gate and preload run; usually the plugin scope. */
    private val scope: CoroutineScope,
    private val log: SculkLog,
    /** Where gate and preload bodies run: a pool that may block, since a body may call a blocking driver. */
    private val work: CoroutineContext,
    private val clock: SculkClock = SculkClock.SYSTEM,
    /** How long an admitted player may take to join before what was loaded for them is released. */
    private val claimWindow: Duration = 10.minutes,
) : LoginGates {
    private class Gate(
        val name: String,
        val timeout: Duration,
        val onFailure: OnFailure,
        val check: suspend (LoginAttempt) -> LoginDecision,
    )

    private class Preload<T : Any>(
        val key: PreloadKey<T>,
        val timeout: Duration,
        val onFailure: OnFailure,
        val load: suspend (LoginAttempt) -> T,
    )

    private class Held(val values: Map<PreloadKey<*>, Any>, val admittedAt: Long) {
        @Volatile var joined: Boolean = false
        val released = AtomicBoolean()
    }

    private val gates = CopyOnWriteArrayList<Gate>()
    private val preloads = CopyOnWriteArrayList<Preload<*>>()
    private val held = ConcurrentHashMap<UUID, Held>()

    /** How many players have loaded values held, joined or not; for tests and diagnostics. */
    public val heldCount: Int get() = held.size

    override fun gate(name: String, timeout: Duration, onFailure: OnFailure, check: suspend (LoginAttempt) -> LoginDecision): SculkHandle {
        require(timeout.isPositive()) { "A gate needs a positive timeout, but '$name' had $timeout." }
        val gate = Gate(name, timeout, onFailure, check)
        gates += gate
        return SculkHandle.once { gates.remove(gate) }
    }

    override fun <T : Any> preload(
        key: PreloadKey<T>,
        timeout: Duration,
        onFailure: OnFailure,
        load: suspend (LoginAttempt) -> T,
    ): SculkHandle {
        require(timeout.isPositive()) { "A preload needs a positive timeout, but '${key.name}' had $timeout." }
        require(preloads.none { it.key === key }) { "${key.name} is already preloaded." }
        val preload = Preload(key, timeout, onFailure, load)
        preloads += preload
        return SculkHandle.once { preloads.remove(preload) }
    }

    override fun <T : Any> preloaded(playerId: UUID, key: PreloadKey<T>): T? = held[playerId]?.values?.get(key)?.let(::cast)

    /** The longest [admit] can take: the slowest preload, since they run at once, then every gate in turn. */
    public fun worstCase(): Duration =
        (preloads.maxOfOrNull { it.timeout } ?: Duration.ZERO) + gates.fold(Duration.ZERO) { total, gate -> total + gate.timeout }

    /** Runs every preload and gate for [connection]; on [LoginDecision.Allow], holds what was loaded for the player. */
    public suspend fun admit(connection: LoginConnection): LoginDecision {
        val values = ConcurrentHashMap<PreloadKey<*>, Any>()
        val attempt = Attempt(connection, values)
        // The first refusal decides: the other loads are cancelled rather than waited for.
        val refused = coroutineScope {
            val pending = preloads.toList().map { preload -> async { load(preload, attempt, values) } }.toMutableList()
            var first: LoginDecision.Deny? = null
            while (first == null && pending.isNotEmpty()) {
                val (done, outcome) = select { pending.forEach { load -> load.onAwait { load to it } } }
                pending.remove(done)
                first = outcome
            }
            pending.forEach { it.cancel() }
            first
        }
        if (refused != null) {
            release(connection.name, values)
            return refused
        }
        for (gate in gates.toList()) {
            val decision = when (
                val outcome =
                    guarded(scope, work, log, connection.name, "Login gate '${gate.name}'", gate.timeout, gate.onFailure) {
                        gate.check(attempt)
                    }
            ) {
                is Guarded.Done -> outcome.value
                is Guarded.Skipped -> LoginDecision.Allow
                is Guarded.Refused -> LoginDecision.Deny(outcome.reason)
            }
            if (decision is LoginDecision.Deny) {
                release(connection.name, values)
                return decision
            }
        }
        val entry = Held(HashMap(values), clock.monotonicNanos())
        held.put(connection.playerId, entry)?.let { release(connection.name, it) }
        return LoginDecision.Allow
    }

    /** The player is in the world: what was loaded for them is now kept until they leave. */
    public fun joined(playerId: UUID) {
        held[playerId]?.joined = true
    }

    /** The connection of [playerId] ended, at whatever stage: releases what was loaded for them. */
    public fun closed(playerId: UUID, name: String = playerId.toString()) {
        held.remove(playerId)?.let { release(name, it) }
    }

    /** Releases what was loaded for admitted players who have not joined within the claim window. */
    public fun sweep() {
        val now = clock.monotonicNanos()
        held.entries.toList().forEach { (id, entry) ->
            if (!entry.joined && now - entry.admittedAt > claimWindow.inWholeNanoseconds && held.remove(id, entry)) {
                release(id.toString(), entry)
            }
        }
    }

    /** Releases everything held; for shutdown. */
    public fun releaseAll() {
        held.keys.toList().forEach { closed(it) }
    }

    private suspend fun <T : Any> load(
        preload: Preload<T>,
        attempt: LoginAttempt,
        into: MutableMap<PreloadKey<*>, Any>,
    ): LoginDecision.Deny? = when (
        val outcome =
            guarded(
                scope,
                work,
                log,
                attempt.name,
                "Preload '${preload.key.name}'",
                preload.timeout,
                preload.onFailure,
                preload.key.release,
            ) {
                preload.load(attempt)
            }
    ) {
        is Guarded.Done -> {
            into[preload.key] = outcome.value
            null
        }

        is Guarded.Skipped -> null

        is Guarded.Refused -> LoginDecision.Deny(outcome.reason)
    }

    private fun release(name: String, entry: Held) {
        if (entry.released.compareAndSet(false, true)) release(name, entry.values)
    }

    private fun release(name: String, values: Map<PreloadKey<*>, Any>) {
        values.forEach { (key, value) ->
            try {
                // Each value was produced by its own key's load.
                @Suppress("UNCHECKED_CAST")
                (key as PreloadKey<Any>).release(value)
            } catch (failure: Exception) {
                log.error("Releasing preload '${key.name}' of $name failed.", failure)
            }
        }
    }

    private class Attempt(private val connection: LoginConnection, private val values: Map<PreloadKey<*>, Any>) : LoginAttempt {
        override val playerId: UUID get() = connection.playerId
        override val name: String get() = connection.name
        override val address: InetAddress? get() = connection.address
        override val virtualHost: String? get() = connection.virtualHost
        override val transferred: Boolean get() = connection.transferred

        override fun <T : Any> preloaded(key: PreloadKey<T>): T? = values[key]?.let(::cast)

        override suspend fun <T : Any> readCookie(key: CookieKey<T>): SculkResult<T?> =
            when (val raw = connection.readCookie(key.asString)) {
                is SculkResult.Success -> key.decodeReceived(raw.value)
                is SculkFailure -> raw
            }
    }
}

// A key is only ever stored with a value its own load produced, so the cast cannot fail.
@Suppress("UNCHECKED_CAST")
private fun <T : Any> cast(value: Any): T = value as T

/** How a guarded step ended: with a value, skipped by [OnFailure.Allow], or refused by [OnFailure.Deny]. */
internal sealed interface Guarded<out R> {
    class Done<R>(val value: R) : Guarded<R>

    data object Skipped : Guarded<Nothing>

    class Refused(val reason: Component) : Guarded<Nothing>
}

/**
 * Runs [block] in [scope] on [work] and waits at most [timeout] for it; a throw or a timeout is logged and resolved by
 * [onFailure]. The wait ends on time even when [block] blocks its thread, as a JDBC call does. A value
 * [block] produces after the wait gave up is handed to [onLate], exactly once, so nothing it holds leaks.
 * Cancellation of the caller propagates.
 */
internal suspend fun <R : Any> guarded(
    scope: CoroutineScope,
    work: CoroutineContext,
    log: SculkLog,
    player: String,
    what: String,
    timeout: Duration,
    onFailure: OnFailure,
    onLate: (R) -> Unit = {},
    block: suspend () -> R,
): Guarded<R> {
    val failed: Guarded<Nothing> = when (onFailure) {
        OnFailure.Allow -> Guarded.Skipped
        is OnFailure.Deny -> Guarded.Refused(onFailure.reason)
    }
    val verdict = if (failed is Guarded.Skipped) "letting them in" else "refusing them"
    val abandoned = AtomicBoolean()
    val lateHandled = AtomicBoolean()
    val late = { value: R ->
        if (lateHandled.compareAndSet(false, true)) {
            try {
                onLate(value)
            } catch (failure: Exception) {
                log.error("Releasing what $what loaded late for $player failed.", failure)
            }
        }
    }
    val running = scope.async(work) {
        block().also { if (abandoned.get()) late(it) }
    }
    return try {
        val value = withTimeoutOrNull(timeout) { running.await() }
        if (value != null) {
            Guarded.Done(value)
        } else {
            abandoned.set(true)
            running.cancel()
            running.invokeOnCompletion { cause -> if (cause == null) late(completedValue(running)) }
            log.warn("$what for $player did not finish within $timeout; $verdict.")
            failed
        }
    } catch (cancelled: CancellationException) {
        abandoned.set(true)
        running.cancel()
        running.invokeOnCompletion { cause -> if (cause == null) late(completedValue(running)) }
        throw cancelled
    } catch (failure: Exception) {
        log.error("$what for $player failed; $verdict.", failure)
        failed
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun <R> completedValue(deferred: Deferred<R>): R = deferred.getCompleted()
