package studio.sculk.execution

import kotlinx.coroutines.suspendCancellableCoroutine
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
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
 * when its scope closed. Cancellable: a cancelled waiter leaves nothing registered on the lifecycle.
 */
@SculkExperimental
@OptIn(SculkInternal::class)
public suspend fun Lifecycle.await(target: LifecyclePhase) {
    suspendCancellableCoroutine { waiting ->
        // Registered first, so the action for target, which may run on another thread at once, finds it to remove.
        val stopping = if (target.isStartup) {
            // A startup action is discarded once shutdown begins; a resumed waiter ignores the cancel.
            whenReachedUntilClosed(LifecyclePhase.STOPPING) {
                waiting.cancel(CancellationException("The lifecycle began stopping before it reached $target."))
            }
        } else {
            SculkHandle.NONE
        }
        val reached = whenReachedUntilClosed(target) {
            stopping.close()
            waiting.resume(Unit)
        }
        waiting.invokeOnCancellation {
            reached.close()
            stopping.close()
        }
    }
}
