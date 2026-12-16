package studio.sculk.valkey

import io.lettuce.core.RedisFuture
import io.lettuce.core.ScriptOutputType
import io.lettuce.core.SetArgs
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.api.async.RedisAsyncCommands
import io.lettuce.core.codec.StringCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.map
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/** [ValkeyKeys] on one Lettuce connection; Lettuce types are touched only here, after [ValkeyConnection.open] found Lettuce. */
internal class LettuceKeys private constructor(
    private val valkey: ValkeyConnection,
    private val connection: StatefulRedisConnection<String, String>,
    override val prefix: String,
) : ValkeyKeys {
    private val closed = AtomicBoolean()

    override val isClosed: Boolean get() = closed.get() || valkey.isClosed

    override suspend fun find(key: String): SculkResult<String?> {
        val full = KeyRules.full(prefix, key)
        return run(key, "read $full") { it.get(full) }
    }

    override suspend fun set(key: String, value: String, ttl: Duration?): SculkResult<Unit> {
        val full = KeyRules.full(prefix, key)
        val args = KeyCommands.setArgs(ttl, onlyIfAbsent = false)
        return run(key, "set $full") { if (args == null) it.set(full, value) else it.set(full, value, args) }.map { }
    }

    override suspend fun setIfAbsent(key: String, value: String, ttl: Duration?): SculkResult<Boolean> {
        val full = KeyRules.full(prefix, key)
        val args = checkNotNull(KeyCommands.setArgs(ttl, onlyIfAbsent = true))
        // SET NX answers OK when it set the key and nil when the key was already set.
        return run(key, "claim $full") { it.set(full, value, args) }.map { it == KeyCommands.OK }
    }

    override suspend fun delete(key: String): SculkResult<Boolean> {
        val full = KeyRules.full(prefix, key)
        return run(key, "delete $full") { it.del(full) }.map { it == 1L }
    }

    override suspend fun compareAndDelete(key: String, expected: String): SculkResult<Boolean> {
        val full = KeyRules.full(prefix, key)
        return run(key, "delete $full if unchanged") {
            it.eval<Long>(KeyCommands.COMPARE_AND_DELETE, ScriptOutputType.INTEGER, arrayOf(full), expected)
        }.map { it == 1L }
    }

    override suspend fun expire(key: String, ttl: Duration): SculkResult<Boolean> {
        val full = KeyRules.full(prefix, key)
        val millis = KeyRules.millis(ttl)
        return run(key, "expire $full") { it.pexpire(full, millis) }
    }

    override suspend fun compareAndExpire(key: String, expected: String, ttl: Duration): SculkResult<Boolean> {
        val full = KeyRules.full(prefix, key)
        val millis = KeyRules.millis(ttl).toString()
        return run(key, "expire $full if unchanged") {
            it.eval<Long>(KeyCommands.COMPARE_AND_EXPIRE, ScriptOutputType.INTEGER, arrayOf(full), expected, millis)
        }.map { it == 1L }
    }

    override suspend fun increment(key: String, by: Long, ttl: Duration?): SculkResult<Long> {
        val full = KeyRules.full(prefix, key)
        if (ttl == null) return run(key, "increment $full") { it.incrby(full, by) }
        val millis = KeyRules.millis(ttl).toString()
        return run(key, "increment $full") {
            it.eval<Long>(KeyCommands.INCREMENT_WITHIN, ScriptOutputType.INTEGER, arrayOf(full), by.toString(), millis)
        }
    }

    private suspend fun <T> run(
        key: String,
        operation: String,
        command: (RedisAsyncCommands<String, String>) -> RedisFuture<T>,
    ): SculkResult<T> {
        KeyRules.keyFailure(key)?.let { return it }
        if (isClosed) return SculkFailure.Closed("Valkey keys under $prefix")
        return try {
            SculkResult.success(valkey.await(command(connection.async())))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (timedOut: TimeoutException) {
            SculkFailure.Timeout("'$operation' on Valkey", valkey.settings.commandTimeout, hint = "The command may still have run.")
        } catch (error: Exception) {
            if (isClosed) SculkFailure.Closed("Valkey keys under $prefix") else SculkFailure.OperationFailed("$operation on Valkey", error)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) connection.close()
    }

    override fun toString(): String = "ValkeyKeys($prefix${if (isClosed) ", closed" else ""})"

    companion object {
        suspend fun open(valkey: ValkeyConnection, prefix: String): SculkResult<ValkeyKeys> {
            var opened: StatefulRedisConnection<String, String>? = null
            return try {
                // Lettuce connects synchronously; Dispatchers.IO keeps that off the caller's thread. The connection is
                // noted inside the block: a cancelled withContext drops what its block returned.
                val connection = withContext(Dispatchers.IO) { valkey.client.connect(StringCodec.UTF8).also { opened = it } }
                SculkResult.success(LettuceKeys(valkey, connection, prefix))
            } catch (error: Exception) {
                opened?.close()
                if (error is CancellationException) throw error
                SculkFailure.OperationFailed("connect to Valkey for keys under $prefix", error)
            }
        }
    }
}

/** The arguments and scripts of [LettuceKeys]; every script reads its key from `KEYS` and its values from `ARGV`, never from its text. */
internal object KeyCommands {
    const val OK = "OK"

    // Deletes or re-expires the key only while it still holds the caller's value, so a holder never touches a successor's.
    const val COMPARE_AND_DELETE =
        "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end"
    const val COMPARE_AND_EXPIRE =
        "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end"

    // PTTL is -1 for a key without expiry, such as one INCRBY just created; a key that already expires keeps its window.
    const val INCREMENT_WITHIN =
        "local value = redis.call('incrby', KEYS[1], ARGV[1]) " +
            "if redis.call('pttl', KEYS[1]) == -1 then redis.call('pexpire', KEYS[1], ARGV[2]) end " +
            "return value"

    /** `NX` when [onlyIfAbsent] and `PX` when [ttl] is set; null when neither applies, for a plain `SET`. */
    fun setArgs(ttl: Duration?, onlyIfAbsent: Boolean): SetArgs? {
        val millis = ttl?.let(KeyRules::millis)
        if (millis == null && !onlyIfAbsent) return null
        return SetArgs().apply {
            if (onlyIfAbsent) nx()
            if (millis != null) px(millis)
        }
    }
}
