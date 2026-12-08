package studio.sculk.itest.harness

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Polls [read] every [interval] until it returns a value, and returns it, or null once [timeout] has passed.
 * Blocking: call it from a thread that may wait, never from a server thread.
 */
fun <T : Any> awaitValue(timeout: Duration, interval: Duration = 50.milliseconds, read: () -> T?): T? {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    while (true) {
        read()?.let { return it }
        if (deadline.hasPassedNow()) return null
        Thread.sleep(interval.inWholeMilliseconds)
    }
}

/**
 * Polls [condition] every [interval] until it holds, and fails with [describe] once [timeout] has passed.
 * Blocking: call it from a thread that may wait, never from a server thread.
 */
fun awaitTrue(timeout: Duration, interval: Duration = 50.milliseconds, describe: () -> String, condition: () -> Boolean) {
    checkNotNull(awaitValue(timeout, interval) { true.takeIf { condition() } }) { "${describe()} within $timeout" }
}
