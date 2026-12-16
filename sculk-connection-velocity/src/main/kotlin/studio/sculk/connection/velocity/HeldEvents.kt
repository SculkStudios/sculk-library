package studio.sculk.connection.velocity

import kotlinx.coroutines.Job
import studio.sculk.execution.SculkScope
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs [handler] in this scope while something waits for it, and calls [release] exactly once when it has ended. When
 * the scope closed before [handler] began, [unbegun] runs first: whoever waits must not take silence for an answer.
 */
internal fun SculkScope.hold(unbegun: () -> Unit, release: () -> Unit, handler: suspend () -> Unit) {
    val began = AtomicBoolean()
    val job: Job? = try {
        launch {
            began.set(true)
            handler()
        }
    } catch (_: IllegalStateException) {
        null
    }
    val ended = {
        try {
            if (!began.get()) unbegun()
        } finally {
            release()
        }
    }
    if (job == null) ended() else job.invokeOnCompletion { ended() }
}
