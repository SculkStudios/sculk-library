package studio.sculk.itest.harness

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Kept apart from Scenarios: the verifier loads the coroutine types these catch, which a suite without coroutines lacks.

/** [Scenarios.verdict] for a suspending [block], which fails as timed out after [timeout]. Other cancellation propagates. */
suspend fun Scenarios.suspendingVerdict(name: String, timeout: Duration = Duration.INFINITE, block: suspend () -> Pair<Boolean, String>) {
    this[name] = try {
        withTimeoutOrNull(timeout) { block() }?.let(::outcome) ?: "FAIL: timed out after $timeout"
    } catch (skip: SkipScenario) {
        "SKIP: ${skip.message}"
    } catch (timedOut: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        "FAIL: ${causes(timedOut)}"
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        "FAIL: ${Scenarios.describe(failure)}"
    }
}

/**
 * Records the outcome [block] returns as [name], usually from [passIf]; a failure records its cause chain.
 * Cancellation other than the [timeout] propagates.
 */
suspend fun Scenarios.scenario(name: String, timeout: Duration = 60.seconds, block: suspend () -> String) {
    this[name] = try {
        withTimeout(timeout) { block() }
    } catch (cancelled: CancellationException) {
        if (cancelled !is TimeoutCancellationException) throw cancelled
        "FAIL: ${causes(cancelled)}"
    } catch (failure: Throwable) {
        "FAIL: ${causes(failure)}"
    }
}
