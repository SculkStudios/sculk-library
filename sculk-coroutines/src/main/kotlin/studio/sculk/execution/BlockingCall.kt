package studio.sculk.execution

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Runs [block], a call that blocks and does not answer cancellation, such as a third-party client
 * with no socket timeout, on a new daemon thread of its own, and waits at most [timeout] for it.
 * Suspends from any context and resumes in the caller's; [block] never runs on a game thread and
 * takes none of the plugin's [ExecutionContext.Async] threads.
 *
 * Returns what [block] returned, a failure it threw as [SculkFailure.OperationFailed] (or the failure
 * of a [SculkFailureException]), or [SculkFailure.Timeout] once [timeout] passes. On a timeout the
 * call is abandoned: its thread is interrupted, which ends calls that honour interruption, and left
 * to finish on its own. When an abandoned call later returns or throws, [onAbandoned] hears of it,
 * by default the failure handler of the caller's scope, as `SculkScope.failures` reports; its result
 * is discarded. A caller cancelled while waiting abandons the call the same way and rethrows, and
 * nothing is reported for it.
 *
 * An abandoned call that never returns keeps its thread blocked until the process ends, as no JVM
 * can stop a thread from outside. Use it for a call there is no other way to bound, not as a
 * substitute for the library's own timeouts. [operation] names the call in failures and in the
 * thread's name, as in `validate the licence`.
 *
 * Throws [IllegalArgumentException] when [timeout] is not positive.
 */
@SculkExperimental
public suspend fun <T> withBlockingCall(
    operation: String,
    timeout: Duration,
    onAbandoned: FailureReporter? = null,
    block: () -> T,
): SculkResult<T> {
    require(timeout.isPositive()) { "A blocking call needs a positive timeout, not $timeout." }
    val reporter = onAbandoned ?: scopeReporter(currentCoroutineContext())
    val call = BlockingCall(operation, timeout, reporter, block)
    call.start()
    return call.await()
}

private class BlockingCall<T>(
    private val operation: String,
    private val timeout: Duration,
    private val reporter: FailureReporter,
    private val block: () -> T,
) {
    private val outcome = CompletableDeferred<Result<T>>()

    // RUNNING until exactly one of the call finishing and the caller giving up wins.
    private val state = AtomicInteger(RUNNING)
    private val started = TimeSource.Monotonic.markNow()
    private val thread = Thread(::run, "sculk-blocking-${operation.take(NAME_LENGTH)}").apply { isDaemon = true }

    fun start() = thread.start()

    suspend fun await(): SculkResult<T> {
        val result = try {
            withTimeoutOrNull(timeout) { outcome.await() }
        } catch (cancelled: CancellationException) {
            if (state.compareAndSet(RUNNING, CANCELLED)) thread.interrupt()
            throw cancelled
        }
        if (result == null) {
            if (state.compareAndSet(RUNNING, ABANDONED)) {
                thread.interrupt()
                return SculkFailure.Timeout(
                    operation,
                    timeout,
                    hint = "The call was abandoned and its thread interrupted; it may stay blocked until it returns on its own.",
                )
            }
        }
        return (result ?: outcome.await()).fold({ SculkResult.success(it) }, ::failureOf)
    }

    private fun run() {
        val result = try {
            Result.success(block())
        } catch (error: Throwable) {
            Result.failure(error)
        }
        outcome.complete(result)
        if (state.compareAndSet(RUNNING, DONE) || state.get() != ABANDONED) return
        val after = started.elapsedNow()
        val late = result.exceptionOrNull()?.let { error ->
            SculkFailure.OperationFailed(operation, error, hint = "It failed $after after it started, after it was abandoned at $timeout.")
        } ?: SculkFailure.Timeout(operation, timeout, hint = "It returned $after after it started; its result was discarded.")
        reporter.report(late)
    }

    private fun failureOf(error: Throwable): SculkFailure = when (error) {
        is SculkFailureException -> error.failure
        else -> SculkFailure.OperationFailed(operation, error)
    }

    private companion object {
        const val RUNNING = 0
        const val DONE = 1
        const val ABANDONED = 2
        const val CANCELLED = 3
        const val NAME_LENGTH = 48
    }
}

/** The failure handler of the scope [context] belongs to, as `SculkScope.failures` reaches it. */
private fun scopeReporter(context: CoroutineContext): FailureReporter = FailureReporter { failure ->
    val error = SculkFailureException(failure)
    val handler = context[CoroutineExceptionHandler]
    if (handler != null) {
        handler.handleException(context, error)
    } else {
        Thread.currentThread().let { it.uncaughtExceptionHandler.uncaughtException(it, error) }
    }
}
