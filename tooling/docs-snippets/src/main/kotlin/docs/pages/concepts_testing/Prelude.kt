package docs.pages.concepts_testing

import docs.given.unreachable
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.runtime.SculkRuntime
import studio.sculk.testkit.FakeDiscord
import studio.sculk.testkit.FakeNetwork
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.assertClean
import studio.sculk.testkit.leakAudit

/** The feature under test in the leak audit examples. */
class Arena(runtime: SculkRuntime) {
    fun open(): Unit = unreachable()
}

/** A minigame round, shorter-lived than the plugin. */
class Round {
    fun finish(): Unit = unreachable()

    companion object {
        fun start(runtime: SculkRuntime): Round = unreachable()
    }
}

/** The fakes a test wired into the plugin under test. */
val database: FakeDatabase get() = unreachable()
val network: FakeNetwork get() = unreachable()
val discord: FakeDiscord get() = unreachable()

/** The failure the test makes the database return. */
val outage: SculkFailure get() = unreachable()
