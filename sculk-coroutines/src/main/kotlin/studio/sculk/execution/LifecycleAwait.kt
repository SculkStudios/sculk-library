package studio.sculk.execution

import kotlinx.coroutines.suspendCancellableCoroutine
import studio.sculk.annotation.SculkExperimental
import studio.sculk.lifecycle.Lifecycle
import studio.sculk.lifecycle.LifecyclePhase
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

/**
 * Suspends until [target] has been entered, and returns at once when it already has. Resumes on the
 * thread that advanced the lifecycle unless the caller's dispatcher says otherwise.
 *
 * Waiting for a startup phase the runtime will now never enter, because [LifecyclePhase.STOPPING]
 * came first, throws [CancellationException], so the waiting coroutine ends quietly as it would
 * when its scope closed. Cancellable.
 */
@SculkExperimental
public suspend fun Lifecycle.await(target: LifecyclePhase) {
    suspendCancellableCoroutine { waiting ->
        whenReached(target) { waiting.resume(Unit) }
        if (target.isStartup && waiting.isActive) {
            // A startup action is discarded once shutdown begins; a resumed waiter ignores the cancel.
            whenReached(LifecyclePhase.STOPPING) {
                waiting.cancel(CancellationException("The lifecycle began stopping before it reached $target."))
            }
        }
    }
}
