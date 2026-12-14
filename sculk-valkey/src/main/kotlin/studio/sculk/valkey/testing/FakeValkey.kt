package studio.sculk.valkey.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.testing.Faults
import studio.sculk.time.SculkClock
import studio.sculk.valkey.KeyRules
import studio.sculk.valkey.ValkeyKeys
import studio.sculk.valkey.ValkeySettings
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/**
 * One Valkey server in memory, for tests of code that uses [ValkeyKeys] and
 * [studio.sculk.valkey.ValkeyLocks] without a server. Each [keys] call is what
 * [ValkeyKeys.open] is on one server, so two of them with one prefix are two servers sharing keys.
 * Keys, values, expiry, the atomic commands and their failures behave as on Valkey, and keys
 * expire by [clock]: a test moves a fake clock past a time to live and the key is gone.
 *
 * It refuses what it cannot model: Valkey never loses a command silently (Lettuce times it out), so
 * [faults] refuses [Faults.Kind.DROP]; and nothing is evicted under memory pressure. Thread-safe.
 */
@SculkExperimental
public class FakeValkey(private val clock: SculkClock = SculkClock.SYSTEM) {
    /**
     * Faults to inject, matched against operations named as the real keys name them: `read <key>`,
     * `set <key>`, `claim <key>`, `delete <key>`, `delete <key> if unchanged`, `expire <key>`,
     * `expire <key> if unchanged` and `increment <key>`, each key with its prefix.
     * [Faults.Kind.FAIL] returns the failure given, having changed nothing; [Faults.Kind.TIME_OUT]
     * returns the [SculkFailure.Timeout] a command past [ValkeySettings.commandTimeout] gives, at once.
     */
    public val faults: Faults = Faults(
        "FakeValkey",
        mapOf(Faults.Kind.DROP to "Valkey never loses a command silently; Lettuce times it out, so use timeOutNext"),
    )

    private class Entry(val value: String, val expiresAt: Long?)

    private val lock = Any()
    private val entries = HashMap<String, Entry>()

    /** Keys under [prefix] on this server. Throws [IllegalArgumentException] for a prefix [ValkeyKeys.open] refuses. */
    public fun keys(prefix: String): ValkeyKeys {
        KeyRules.prefix(prefix)
        return FakeKeys(prefix)
    }

    /** Every key set now, with its prefix, and its value. */
    public fun entries(): Map<String, String> = synchronized(lock) {
        purge()
        entries.mapValues { it.value.value }
    }

    /** How long [key], given with its prefix, has left to live; null when it does not expire or is not set. */
    public fun timeToLive(key: String): Duration? = synchronized(lock) {
        live(key)?.expiresAt?.let { (it - clock.monotonicNanos()).nanoseconds }
    }

    private fun live(key: String): Entry? {
        val entry = entries[key] ?: return null
        if (entry.expiresAt != null && entry.expiresAt <= clock.monotonicNanos()) {
            entries.remove(key)
            return null
        }
        return entry
    }

    private fun purge() {
        val now = clock.monotonicNanos()
        entries.values.removeIf { it.expiresAt != null && it.expiresAt <= now }
    }

    private fun expiry(ttl: Duration?): Long? = ttl?.let { clock.monotonicNanos() + KeyRules.millis(it) * NANOS_PER_MILLI }

    private inner class FakeKeys(override val prefix: String) : ValkeyKeys {
        private val closed = AtomicBoolean()

        override val isClosed: Boolean get() = closed.get()

        override suspend fun find(key: String): SculkResult<String?> = command("read", key) { full -> live(full)?.value }

        override suspend fun set(key: String, value: String, ttl: Duration?): SculkResult<Unit> {
            val expiresAt = expiry(ttl)
            return command("set", key) { full -> entries[full] = Entry(value, expiresAt) }
        }

        override suspend fun setIfAbsent(key: String, value: String, ttl: Duration?): SculkResult<Boolean> {
            val expiresAt = expiry(ttl)
            return command("claim", key) { full ->
                if (live(full) != null) return@command false
                entries[full] = Entry(value, expiresAt)
                true
            }
        }

        override suspend fun delete(key: String): SculkResult<Boolean> = command("delete", key) { full ->
            live(full) != null && entries.remove(full) != null
        }

        override suspend fun compareAndDelete(key: String, expected: String): SculkResult<Boolean> =
            command("delete", key, " if unchanged") { full ->
                live(full)?.value == expected && entries.remove(full) != null
            }

        override suspend fun expire(key: String, ttl: Duration): SculkResult<Boolean> {
            val expiresAt = expiry(ttl)
            return command("expire", key) { full -> reexpire(full, null, expiresAt) }
        }

        override suspend fun compareAndExpire(key: String, expected: String, ttl: Duration): SculkResult<Boolean> {
            val expiresAt = expiry(ttl)
            return command("expire", key, " if unchanged") { full -> reexpire(full, expected, expiresAt) }
        }

        override suspend fun increment(key: String, by: Long, ttl: Duration?): SculkResult<Long> {
            val expiresAt = expiry(ttl)
            return command("increment", key) { full ->
                val held = live(full)
                val current = if (held == null) 0L else parseInteger(held.value)
                val next = Math.addExact(current, by)
                entries[full] = Entry(next.toString(), held?.expiresAt ?: expiresAt)
                next
            }
        }

        private fun reexpire(full: String, expected: String?, expiresAt: Long?): Boolean {
            val held = live(full) ?: return false
            if (expected != null && held.value != expected) return false
            entries[full] = Entry(held.value, expiresAt)
            return true
        }

        // Valkey answers INCRBY on such a value with this error, and the real keys report it the same way.
        private fun parseInteger(value: String): Long =
            value.toLongOrNull() ?: throw IllegalStateException("ERR value is not an integer or out of range")

        private fun <T> command(verb: String, key: String, suffix: String = "", block: (String) -> T): SculkResult<T> {
            KeyRules.keyFailure(key)?.let { return it }
            val full = KeyRules.full(prefix, key)
            val operation = "$verb $full$suffix"
            if (isClosed) return SculkFailure.Closed("Valkey keys under $prefix")
            faults.take(operation, INJECTABLE)?.let { fault ->
                return fault.failure ?: SculkFailure.Timeout(
                    "'$operation' on Valkey",
                    COMMAND_TIMEOUT,
                    hint = "Injected by FakeValkey.faults, as a command past ValkeySettings.commandTimeout fails.",
                )
            }
            return try {
                SculkResult.success(synchronized(lock) { block(full) })
            } catch (error: RuntimeException) {
                SculkFailure.OperationFailed("$operation on Valkey", error)
            }
        }

        override fun close() {
            closed.set(true)
        }

        override fun toString(): String = "FakeValkey.keys($prefix${if (isClosed) ", closed" else ""})"
    }

    override fun toString(): String = "FakeValkey(${entries().size} keys)"

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
        val INJECTABLE = setOf(Faults.Kind.FAIL, Faults.Kind.TIME_OUT)

        // ValkeySettings' default commandTimeout.
        val COMMAND_TIMEOUT: Duration = ValkeySettings("localhost").commandTimeout
    }
}
