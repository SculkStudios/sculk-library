package studio.sculk.velocity

import studio.sculk.execution.SculkScope
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs [handler] in [scope] and calls [resume] exactly once when it ends, however it ends: done,
 * failed, cancelled before it started, or never started because [scope] had closed, so Velocity never
 * waits forever on an event and is never resumed twice. A handler of a closed scope does not run.
 */
internal fun launchThenResume(scope: SculkScope, resume: () -> Unit, handler: suspend () -> Unit) {
    val resumed = AtomicBoolean()
    val once = { if (resumed.compareAndSet(false, true)) resume() }
    val job = try {
        scope.launch { handler() }
    } catch (_: IllegalStateException) {
        // The scope closed between the event firing and this launch.
        once()
        return
    }
    // A job cancelled before it starts never runs its body, so a finally block there would never resume.
    job.invokeOnCompletion { once() }
}
