package studio.sculk.valkey

import io.lettuce.core.ClientOptions
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisURI
import io.lettuce.core.SocketOptions
import io.lettuce.core.TimeoutOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.future.await
import kotlinx.coroutines.future.future
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.SculkScope
import studio.sculk.integration.IntegrationLoader
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.toJavaDuration

/**
 * One Valkey client, shared by the Valkey cache and network modules so a plugin configures Valkey
 * once. Every module opens its own connections on it, which it closes itself; closing this closes
 * the client, so close it after them, or let the scope close everything.
 */
@SculkExperimental
public class ValkeyConnection private constructor(
    /** What this connection was opened with. */
    public val settings: ValkeySettings,
    private val lettuce: RedisClient,
) : SculkHandle {
    private val closed = AtomicBoolean()

    /** Whether [close] ran, directly or with the scope. */
    public val isClosed: Boolean get() = closed.get()

    /**
     * The Lettuce client, for Sculk's own Valkey modules. A plugin that wants commands of its own may use
     * it, but its type and limits change with Lettuce.
     */
    @SculkInternal
    public val client: RedisClient get() = lettuce

    /** The result of a command, or [TimeoutException] once Valkey has not answered within [ValkeySettings.commandTimeout]. */
    @SculkInternal
    public suspend fun <T> await(command: CompletionStage<T>): T = try {
        withTimeout(settings.commandTimeout) { command.await() }
    } catch (timedOut: TimeoutCancellationException) {
        throw TimeoutException("Valkey did not answer within ${settings.commandTimeout}.").apply { initCause(timedOut) }
    }

    // Shutting Netty down can take seconds; a scope may close on a tick thread, so it is not waited for.
    override fun close() {
        if (closed.compareAndSet(false, true)) lettuce.shutdownAsync(0, SHUTDOWN_SECONDS, TimeUnit.SECONDS)
    }

    override fun toString(): String = "ValkeyConnection(${settings.host}:${settings.port}${if (isClosed) ", closed" else ""})"

    @SculkExperimental
    public companion object {
        private const val SHUTDOWN_SECONDS = 2L

        /**
         * Connects to Valkey with [settings], owned by [scope]: the client closes with the scope at the
         * latest, or earlier with [close]. One connection is made and closed again, so a wrong address,
         * password or TLS setting fails here rather than at first use.
         *
         * Fails with [SculkFailure.MissingIntegration] when Lettuce is not on the classpath and with
         * [SculkFailure.OperationFailed] when Valkey cannot be reached. Throws [IllegalStateException]
         * when [scope] is already closed.
         */
        public suspend fun open(scope: SculkScope, settings: ValkeySettings): SculkResult<ValkeyConnection> {
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; a connection opened in it would never close." }
            if (!IntegrationLoader.present("io.lettuce.core.RedisClient", ValkeyConnection::class.java)) {
                return SculkFailure.MissingIntegration(
                    "Lettuce",
                    hint = "List io.lettuce:lettuce-core under libraries in plugin.yml; Sculk does not bundle it.",
                )
            }
            val client = LettuceClients.create(settings)
            val connection = ValkeyConnection(settings, client)
            return try {
                // Lettuce connects synchronously; non-cancellable so a cancelled open still closes what it made.
                withContext(Dispatchers.IO + NonCancellable) { client.connect().close() }
                SculkResult.success(scope.resources.own(connection))
            } catch (error: Exception) {
                connection.close()
                if (error is CancellationException) throw error
                SculkFailure.OperationFailed("connect to Valkey at ${settings.host}:${settings.port}", error)
            }
        }

        /** [open] for Java: runs in [scope] and completes the future with the connection or why it could not connect. */
        @JvmStatic
        public fun openAsync(scope: SculkScope, settings: ValkeySettings): CompletableFuture<SculkResult<ValkeyConnection>> =
            scope.future { open(scope, settings) }
    }
}

// Every Lettuce type is touched only here and after the presence check, so a missing Lettuce is a failure, not a crash.
internal object LettuceClients {
    fun create(settings: ValkeySettings): RedisClient = RedisClient.create(uri(settings)).apply { options = options(settings) }

    private fun uri(settings: ValkeySettings): RedisURI = RedisURI.builder()
        .withHost(settings.host)
        .withPort(settings.port)
        .withSsl(settings.tls)
        .withDatabase(settings.database)
        .withTimeout(settings.commandTimeout.toJavaDuration())
        .apply {
            val password = settings.password?.reveal()
            if (password != null) {
                val username = settings.username
                if (username != null) withAuthentication(username, password) else withPassword(password.toCharArray())
            }
        }
        .build()

    // Lettuce's defaults queue commands without limit and never time them out, so an outage would
    // make every call wait and memory grow until Valkey returns.
    private fun options(settings: ValkeySettings): ClientOptions = ClientOptions.builder()
        .requestQueueSize(settings.requestQueueSize)
        .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
        .timeoutOptions(TimeoutOptions.enabled(settings.commandTimeout.toJavaDuration()))
        .socketOptions(SocketOptions.builder().connectTimeout(settings.connectTimeout.toJavaDuration()).build())
        .build()
}
