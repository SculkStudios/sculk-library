package studio.sculk.placeholder

import studio.sculk.SculkFailure
import studio.sculk.execution.SculkScope
import studio.sculk.runtime.SculkLog

/**
 * Where a registry made without a log writes: warnings and errors become failures of [scope], which the
 * runtime writes to the plugin's log; information has nowhere to go and is dropped.
 */
internal class ScopeFailureLog(private val scope: SculkScope) : SculkLog {
    override fun info(message: String) = Unit

    override fun warn(message: String, cause: Throwable?) = scope.failures.report(PlaceholderFailure(message, cause))

    override fun error(message: String, cause: Throwable?) = scope.failures.report(PlaceholderFailure(message, cause))
}

/** A placeholder problem worded in full by the code that found it. */
internal class PlaceholderFailure(override val message: String, override val cause: Throwable?) : SculkFailure()
