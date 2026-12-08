package studio.sculk.testkit

import studio.sculk.annotation.SculkExperimental
import studio.sculk.failure.FailureReport
import studio.sculk.failure.FailureSink

/** A [FailureSink] that keeps every report it receives, for assertions on what a plugin reported. Thread-safe. */
@SculkExperimental
public class RecordingFailureSink : FailureSink {
    private val recorded = mutableListOf<FailureReport>()

    /** Every report received, oldest first. */
    public val reports: List<FailureReport> get() = synchronized(recorded) { recorded.toList() }

    override suspend fun write(report: FailureReport) {
        synchronized(recorded) { recorded += report }
    }
}
