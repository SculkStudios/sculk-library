package studio.sculk.valkey

import kotlinx.coroutines.future.future
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.SculkScope
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration

/**
 * Atomic commands on text keys in Valkey (or Redis), every key under [prefix] as `prefix:key`, so
 * plugins sharing one Valkey never touch each other's keys. Every server that opens keys with the
 * same prefix sees the same values, and each command is atomic on the server: two servers that call
 * [setIfAbsent] on one key at once get exactly one `true` between them.
 *
 * Every function suspends from any context without blocking a thread and resumes in the caller's.
 * Failures are [SculkFailure.Timeout] when Valkey has not answered within the connection's
 * [ValkeySettings.commandTimeout], [SculkFailure.Closed] once these keys or their connection are
 * closed, and [SculkFailure.OperationFailed] otherwise, such as [increment] on a value that is not
 * an integer. A command that timed out may still have run.
 *
 * A key is any text of 1 to [MAX_KEY] characters; another fails with [SculkFailure.InvalidInput],
 * since keys are often built from what players or server lists send. A time to live under one
 * millisecond or infinite throws [IllegalArgumentException]: that is a mistake in the calling code.
 *
 * Values are kept until deleted or expired, or until Valkey evicts them under its `maxmemory`
 * policy; nothing here makes Valkey durable. Keep what must survive a Valkey restart in a database.
 * `FakeValkey` in the `testing` package models these keys in memory.
 */
@SculkExperimental
public interface ValkeyKeys : SculkHandle {
    /** What every key is stored under, as `prefix:key`. */
    public val prefix: String

    /** Whether [close] ran, directly or with the scope, or the connection these keys use closed. */
    public val isClosed: Boolean

    /** The value of [key], or null when it is not set or has expired. */
    public suspend fun find(key: String): SculkResult<String?>

    /** Sets [key] to [value], replacing what it held, for [ttl] or until deleted when [ttl] is null. */
    public suspend fun set(key: String, value: String, ttl: Duration? = null): SculkResult<Unit>

    /**
     * Sets [key] to [value] only when it is not set, for [ttl] or until deleted when [ttl] is null,
     * and returns whether it did (`SET NX PX`). Of every caller on every server racing for one key,
     * exactly one gets true; the rest get false and change nothing. A caller whose answer was lost, such
     * as on a [SculkFailure.Timeout], cannot tell from a later false whether its own write landed;
     * [ValkeyClaims] can.
     */
    public suspend fun setIfAbsent(key: String, value: String, ttl: Duration? = null): SculkResult<Boolean>

    /** Deletes [key]; true when it was set. */
    public suspend fun delete(key: String): SculkResult<Boolean>

    /**
     * Deletes [key] only while it holds [expected], in one step on the server, and returns whether it
     * did. A value that changed or expired in the meantime is left alone, so a claim or a lock is
     * released only by its holder.
     */
    public suspend fun compareAndDelete(key: String, expected: String): SculkResult<Boolean>

    /** Makes [key] expire [ttl] from now, replacing any expiry it had; false when it is not set. */
    public suspend fun expire(key: String, ttl: Duration): SculkResult<Boolean>

    /** [expire], only while [key] holds [expected], in one step on the server; false otherwise. */
    public suspend fun compareAndExpire(key: String, expected: String, ttl: Duration): SculkResult<Boolean>

    /**
     * Adds [by] to the integer [key] holds, a missing key counting as zero, and returns the new value
     * (`INCRBY`). With [ttl], a key that has no expiry then, such as one this call created, expires
     * [ttl] from now and later increments leave that expiry alone, so a counter counts within a
     * window that starts with its first increment. Fails with [SculkFailure.OperationFailed] when the
     * value is not an integer or the sum leaves the range of a [Long].
     */
    public suspend fun increment(key: String, by: Long = 1, ttl: Duration? = null): SculkResult<Long>

    @SculkExperimental
    public companion object {
        /** The longest key accepted, in characters, prefix excluded. */
        public const val MAX_KEY: Int = 1024

        /**
         * Opens one connection on [valkey] for keys under [prefix], owned by [scope]: it closes with the
         * scope at the latest, or earlier with [close]; [valkey] stays open for whatever else shares it.
         * Name [prefix] for the plugin, such as `daisyvotes`, so it shares no key with another.
         *
         * Fails with [SculkFailure.Closed] when [valkey] is closed and with
         * [SculkFailure.OperationFailed] when Valkey cannot be reached. Throws
         * [IllegalArgumentException] for a prefix that is not 1 to 64 letters, digits, `:`, `_`, `.`
         * or `-`, and [IllegalStateException] when [scope] is already closed.
         */
        public suspend fun open(scope: SculkScope, valkey: ValkeyConnection, prefix: String): SculkResult<ValkeyKeys> {
            KeyRules.prefix(prefix)
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; keys opened in it would never close." }
            if (valkey.isClosed) return SculkFailure.Closed("The Valkey connection")
            return LettuceKeys.open(valkey, prefix).also { opened ->
                if (opened is SculkResult.Success) scope.resources.own(opened.value)
            }
        }

        /** [open] for Java: runs in [scope] and completes the future with the keys or why they could not open. */
        @JvmStatic
        public fun openAsync(scope: SculkScope, valkey: ValkeyConnection, prefix: String): CompletableFuture<SculkResult<ValkeyKeys>> =
            scope.future { open(scope, valkey, prefix) }
    }
}

/** The checks every [ValkeyKeys], the fake included, applies before a command, so both refuse the same calls. */
internal object KeyRules {
    fun prefix(prefix: String): Unit = requireKeyPrefix(prefix)

    // Keys are often built from what players or server lists send, so a bad one is a failure, not a bug.
    fun keyFailure(key: String): SculkFailure? {
        if (key.isNotEmpty() && key.length <= ValkeyKeys.MAX_KEY) return null
        return SculkFailure.InvalidInput("Valkey key", "1 to ${ValkeyKeys.MAX_KEY} characters", "${key.length} characters")
    }

    /** [ttl] in whole milliseconds, as `PX` and `PEXPIRE` take it. */
    fun millis(ttl: Duration): Long {
        require(ttl.isFinite() && ttl.inWholeMilliseconds >= 1) { "A time to live is at least one millisecond and finite, not $ttl." }
        return ttl.inWholeMilliseconds
    }

    fun full(prefix: String, key: String): String = "$prefix:$key"
}

private val KEY_PREFIX = Regex("""[A-Za-z0-9:_.-]{1,64}""")

/**
 * Throws [IllegalArgumentException] unless [prefix] is 1 to 64 letters, digits, `:`, `_`, `.` or `-`:
 * the namespace every Sculk store on Valkey keeps its keys under, checked the same way by each.
 */
@SculkInternal
public fun requireKeyPrefix(prefix: String) {
    require(KEY_PREFIX.matches(prefix)) { "A key prefix is 1 to 64 letters, digits, ':', '_', '.' or '-', not '$prefix'." }
}
