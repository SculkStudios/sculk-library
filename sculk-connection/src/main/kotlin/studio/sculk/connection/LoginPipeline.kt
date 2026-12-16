package studio.sculk.connection

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import java.util.concurrent.atomic.AtomicReference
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
 * its timeout and failure policy, and the values held per admission until [closed] or [sweep]
 * releases them. The platform calls [admit] for each login, [joined] when the player is in, and
 * [closed] when the connection ends at any stage.
 *
 * What a login loaded belongs to that login, not to its player: a player who logs in again while an
 * older connection is still open holds two admissions, and the older connection closing releases
 * only its own.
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

    /** One allowed login and what it loaded. [joined] changes only under the pipeline's lock. */
    private class Admission(val connection: LoginConnection, val values: Map<PreloadKey<*>, Any>, val admittedAt: Long) {
        var joined: Boolean = false
        val released = AtomicBoolean()
    }

    private val gates = CopyOnWriteArrayList<Gate>()
    private val preloads = CopyOnWriteArrayList<Preload<*>>()

    // Each player's admissions, oldest first, guarded by lock; values are released after the lock is let go.
    private val lock = Any()
    private val admissions = HashMap<UUID, MutableList<Admission>>()

    /** True while nothing is loaded and nobody is asked, so every login is let in. */
    public val isEmpty: Boolean get() = gates.isEmpty() && preloads.isEmpty()

    /** How many admissions have loaded values held, joined or not; for tests and diagnostics. */
    public val heldCount: Int get() = synchronized(lock) { admissions.values.sumOf { it.size } }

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

    override fun <T : Any> preloaded(playerId: UUID, key: PreloadKey<T>): T? =
        synchronized(lock) { admissions[playerId]?.lastOrNull() }?.values?.get(key)?.let(::cast)

    /** The longest [admit] can take: the slowest preload, since they run at once, then every gate in turn. */
    public fun worstCase(): Duration =
        (preloads.maxOfOrNull { it.timeout } ?: Duration.ZERO) + gates.fold(Duration.ZERO) { total, gate -> total + gate.timeout }

    /** Runs every preload and gate for [connection]; on [LoginDecision.Allow], holds what was loaded until [connection] closes. */
    public suspend fun admit(connection: LoginConnection): LoginDecision {
        val values = ConcurrentHashMap<PreloadKey<*>, Any>()
        var held = false
        try {
            val decision = decide(connection, values)
            if (decision == LoginDecision.Allow) {
                val admission = Admission(connection, HashMap(values), clock.monotonicNanos())
                synchronized(lock) { admissions.getOrPut(connection.playerId) { mutableListOf() } += admission }
                held = true
            }
            return decision
        } finally {
            // Refused, cancelled or failed part way: nothing else knows these values, so they are let go here.
            if (!held) release(connection.name, values)
        }
    }

    private suspend fun decide(connection: LoginConnection, values: ConcurrentHashMap<PreloadKey<*>, Any>): LoginDecision {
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
        if (refused != null) return refused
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
            if (decision is LoginDecision.Deny) return decision
        }
        return LoginDecision.Allow
    }

    /**
     * [playerId] is in the world: their newest admission that has not joined is kept until its
     * connection closes, past the claim window.
     */
    public fun joined(playerId: UUID) {
        synchronized(lock) { admissions[playerId]?.lastOrNull { !it.joined }?.joined = true }
    }

    /** [connection], which [admit] let in, ended at whatever stage: releases what was loaded for it and nothing else. */
    public fun closed(connection: LoginConnection) {
        val admission = synchronized(lock) {
            admissions[connection.playerId]?.firstOrNull { it.connection === connection }?.also(::remove)
        }
        admission?.let { release(connection.name, it) }
    }

    /**
     * A connection of [playerId] ended, for a platform whose close event names only the player: releases
     * their oldest joined admission, or their oldest one when none joined. A second login joins only once
     * the session it replaces has closed, so a close that leaves nobody [online] is the joined one's. While
     * their session plays on, what closed is a login refused after it was let in here, as a full server does:
     * their oldest admission that has not joined is released, or nothing when there is none.
     */
    public fun closed(playerId: UUID, name: String = playerId.toString(), online: Boolean = false) {
        val admission = synchronized(lock) {
            val list = admissions[playerId] ?: return
            val ended = if (online) list.firstOrNull { !it.joined } ?: return else list.firstOrNull { it.joined } ?: list.first()
            ended.also(::remove)
        }
        release(name, admission)
    }

    /** Releases what was loaded for admissions that have not joined within the claim window. */
    public fun sweep() {
        val now = clock.monotonicNanos()
        val expired = synchronized(lock) {
            admissions.values.flatMap { list -> list.filter { !it.joined && now - it.admittedAt > claimWindow.inWholeNanoseconds } }
                .onEach(::remove)
        }
        expired.forEach { release(it.connection.name, it) }
    }

    /** Releases everything held; for shutdown. */
    public fun releaseAll() {
        val all = synchronized(lock) { admissions.values.flatten().also { admissions.clear() } }
        all.forEach { release(it.connection.name, it) }
    }

    // Callers hold lock.
    private fun remove(admission: Admission) {
        val id = admission.connection.playerId
        val list = admissions[id] ?: return
        list.remove(admission)
        if (list.isEmpty()) admissions.remove(id)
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

    private fun release(name: String, admission: Admission) {
        if (admission.released.compareAndSet(false, true)) release(name, admission.values)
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
 * Cancellation of the caller propagates; one that only [block] threw, as its own `withTimeout` does, is a failure.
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
    val produced = AtomicReference<R?>()
    // Both sides publish before they look, and whoever takes the value out releases it: a job can be cancelled
    // after [block] returned, so the value is never read from the job alone.
    val releaseAbandoned = {
        if (abandoned.get()) {
            produced.getAndSet(null)?.let { value ->
                try {
                    onLate(value)
                } catch (failure: Exception) {
                    log.error("Releasing what $what loaded late for $player failed.", failure)
                }
            }
        }
    }
    val running = scope.async(work) {
        block().also {
            produced.set(it)
            releaseAbandoned()
        }
    }
    var taken = false
    return try {
        val value = withTimeoutOrNull(timeout) { running.await() }
        if (value != null) {
            taken = true
            Guarded.Done(value)
        } else {
            log.warn("$what for $player did not finish within $timeout; $verdict.")
            failed
        }
    } catch (cancelled: CancellationException) {
        // Security boundary: a check that ended itself decided nothing, so it must not pass for the caller leaving.
        currentCoroutineContext().ensureActive()
        log.error("$what for $player was cancelled; $verdict.", cancelled)
        failed
    } catch (failure: Exception) {
        log.error("$what for $player failed; $verdict.", failure)
        failed
    } finally {
        if (!taken) {
            running.cancel()
            abandoned.set(true)
            releaseAbandoned()
        }
    }
}
