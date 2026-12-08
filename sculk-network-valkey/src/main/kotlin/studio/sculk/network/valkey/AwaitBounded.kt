package studio.sculk.network.valkey

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeoutException
import kotlin.time.Duration

/** The command's result, or [TimeoutException] when Valkey has not answered within [limit], the connection's command timeout. */
internal suspend fun <T> CompletionStage<T>.awaitBounded(limit: Duration): T = try {
    withTimeout(limit) { await() }
} catch (timedOut: TimeoutCancellationException) {
    throw TimeoutException("Valkey did not answer within $limit.").apply { initCause(timedOut) }
}
