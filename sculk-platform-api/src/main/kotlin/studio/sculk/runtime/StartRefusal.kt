package studio.sculk.runtime

import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.annotation.SculkExperimental

/**
 * A plugin declined to start for a reason its server owner can fix: a missing licence key, a setting
 * left unset, a required service that is unreachable. [message] and [hint] are shown to the owner.
 */
@SculkExperimental
public class StartRefused(override val message: String, override val hint: String? = null) : SculkFailure()

/**
 * Ends `start()` with [failure]: the plugin is disabled, or on Velocity its runtime closed, and the log
 * shows [SculkFailure.describe] on one line, with a stack trace only for the failure's own cause.
 */
@SculkExperimental
public fun refuseStart(failure: SculkFailure): Nothing = throw SculkFailureException(failure)

/** Ends `start()` with a [StartRefused] built from [reason] and [hint], as [refuseStart] does. */
@SculkExperimental
public fun refuseStart(reason: String, hint: String? = null): Nothing = refuseStart(StartRefused(reason, hint))

/**
 * Logs at error level why [plugin] did not start, followed by [outcome]. A [SculkFailureException], which
 * [refuseStart] and `getOrThrow()` throw, is a deliberate failure: one line with the failure's sentence and
 * only that failure's cause. Any other throwable is a bug and is logged with its full stack trace.
 */
@SculkExperimental
public fun SculkLog.startFailed(plugin: String, outcome: String, failure: Throwable) {
    if (failure is SculkFailureException) {
        error("$plugin did not start: ${failure.failure.describe()} $outcome", failure.failure.cause)
    } else {
        error("$plugin failed to start. $outcome", failure)
    }
}
