package studio.sculk

import studio.sculk.annotation.SculkStable

/**
 * Hears about failures of work that runs in the background, where no caller waits for a result: a
 * write that did not reach a server, a handler that threw, a schema change that could not be made.
 * Every resource a plugin opens takes one as `onFailure`, defaulting to its scope's
 * (`SculkScope.failures`), which a platform runtime writes to the plugin's log.
 *
 * Called from any thread, often a network or pool thread: it must be quick and must not block.
 */
@SculkStable
public fun interface FailureReporter {
    /** Records [failure]; must not throw. */
    public fun report(failure: SculkFailure)

    @SculkStable
    public companion object {
        /** Drops every failure. For tests that assert nothing about them; production code keeps the scope's default. */
        public val IGNORE: FailureReporter = FailureReporter {}
    }
}
