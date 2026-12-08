package studio.sculk.network.valkey

import io.lettuce.core.ClientOptions
import io.lettuce.core.RedisClient
import io.lettuce.core.TimeoutOptions
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * Lettuce's defaults queue commands without limit and never time them out, so during an outage
 * every call waits and memory grows until Valkey returns. Each limit is applied only where the
 * plugin left Lettuce's default, and it applies to every connection the client opens afterwards.
 */
internal object ClientLimits {
    const val REQUEST_QUEUE = 10_000
    val COMMAND_TIMEOUT = 10.seconds

    fun apply(client: RedisClient) {
        val options = client.options
        val builder = options.mutate()
        if (options.requestQueueSize == Int.MAX_VALUE) builder.requestQueueSize(REQUEST_QUEUE)
        if (options.disconnectedBehavior == ClientOptions.DisconnectedBehavior.DEFAULT) {
            builder.disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
        }
        if (!options.timeoutOptions.isTimeoutCommands) builder.timeoutOptions(TimeoutOptions.enabled(COMMAND_TIMEOUT.toJavaDuration()))
        client.options = builder.build()
    }
}

/** The command's result, or [TimeoutException] when Valkey has not answered within [ClientLimits.COMMAND_TIMEOUT]. */
internal suspend fun <T> CompletionStage<T>.awaitBounded(): T = try {
    withTimeout(ClientLimits.COMMAND_TIMEOUT) { await() }
} catch (timedOut: TimeoutCancellationException) {
    throw TimeoutException("Valkey did not answer within ${ClientLimits.COMMAND_TIMEOUT}.").apply { initCause(timedOut) }
}
