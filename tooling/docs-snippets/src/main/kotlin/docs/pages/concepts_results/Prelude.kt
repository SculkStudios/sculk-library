package docs.pages.concepts_results

import docs.given.unreachable
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.Database
import studio.sculk.data.DatabaseSettings
import studio.sculk.failure.FailureSettings
import studio.sculk.failure.FailureSink
import studio.sculk.failure.Failures
import studio.sculk.getOrElse
import studio.sculk.runtime.Outage
import studio.sculk.runtime.QuietLog
import kotlin.time.Duration.Companion.minutes

/** The database settings the plugin read from its config. */
val settings: DatabaseSettings get() = unreachable()

/** The database password from those settings, held as a secret. */
val databasePassword: Secret get() = unreachable()

/** Whatever the plugin counts failures with. */
interface Metrics {
    fun count(failure: SculkFailure)
}

val metrics: Metrics get() = unreachable()

/** Whether the plugin's config turns debug lines on. */
val debugEnabled: Boolean get() = unreachable()
