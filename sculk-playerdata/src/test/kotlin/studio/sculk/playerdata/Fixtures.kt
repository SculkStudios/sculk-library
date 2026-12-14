@file:OptIn(ExperimentalCoroutinesApi::class)

package studio.sculk.playerdata

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import studio.sculk.SculkFailure
import studio.sculk.execution.SculkScope
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.playerdata.testing.FakePlayerStore
import studio.sculk.testkit.FakeExecutor
import studio.sculk.time.SculkClock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Serializable
data class Profile(val coins: Long = 0, val stats: Map<String, Int> = emptyMap())

/** A plugin scope, a fake store and the failures reported, all on one test's virtual time. */
class Harness(val test: TestScope) {
    val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }
    val store = FakePlayerStore<Profile>()
    val failures = CopyOnWriteArrayList<SculkFailure>()
    val work = StandardTestDispatcher(test.testScheduler)
    val clock = object : SculkClock {
        override fun now(): Instant = Instant.ofEpochMilli(test.testScheduler.currentTime)

        override fun monotonicNanos(): Long = test.testScheduler.currentTime * 1_000_000
    }

    fun profiles(settings: PlayerDataSettings = SETTINGS): FakePlayerData<Profile> =
        FakePlayerData(scope, store, settings, failures::add, work, clock) { Profile() }

    fun sessions(settings: PlayerDataSettings = SETTINGS): PlayerSessions<Profile> =
        PlayerSessions(scope.child("sessions"), settings, store, { Profile() }, failures::add, work, clock)

    companion object {
        val SETTINGS = PlayerDataSettings("test", loadTimeout = 5.seconds, autosaveEvery = 5.minutes, unloadAfter = 1.minutes)
    }
}

/** Runs [block] on virtual time, closing the plugin scope afterwards so no timer outlives the test. */
fun harness(block: suspend Harness.() -> Unit) = runTest {
    val harness = Harness(this)
    try {
        harness.block()
    } finally {
        harness.scope.close()
    }
}

val steve: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
val alex: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000b")
