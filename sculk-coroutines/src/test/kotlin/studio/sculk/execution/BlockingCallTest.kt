package studio.sculk.execution

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@OptIn(SculkExperimental::class)
class BlockingCallTest {
    private val abandoned = CopyOnWriteArrayList<SculkFailure>()
    private val reporter = FailureReporter { abandoned += it }

    // Real time: the timeout bounds a real thread, not the test scheduler.
    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    @Test
    fun `a call that returns in time gives its value from a thread of its own`() = real {
        val result = withBlockingCall("read the name", 5.seconds, reporter) { Thread.currentThread().name }

        val name = assertInstanceOf(SculkResult.Success::class.java, result).value as String
        assertTrue(name.startsWith("sculk-blocking-read the name"), name)
    }

    @Test
    fun `a call that throws is a failure naming the operation and a thrown failure keeps its own`() = real {
        val failed = withBlockingCall("validate", 5.seconds, reporter) { error("no route to host") }
        val refused = withBlockingCall("validate", 5.seconds, reporter) {
            throw SculkFailureException(SculkFailure.InvalidInput("licence", "a valid key", "an expired one"))
        }

        assertEquals("validate", assertInstanceOf(SculkFailure.OperationFailed::class.java, failed).operation)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, refused)
    }

    @Test
    fun `a call blocked past the timeout returns a timeout on time and is interrupted and reported when it ends`() = real {
        val ended = CountDownLatch(1)
        val started = TimeSource.Monotonic.markNow()

        val result = withBlockingCall("validate the licence", 200.milliseconds, reporter) {
            try {
                Thread.sleep(60_000)
            } finally {
                ended.countDown()
            }
        }

        assertTrue(started.elapsedNow() < 5.seconds, "the caller waited ${started.elapsedNow()}")
        assertEquals(200.milliseconds, assertInstanceOf(SculkFailure.Timeout::class.java, result).limit)
        assertTrue(ended.await(5, TimeUnit.SECONDS), "the interrupt ended the sleeping call")
        awaitReport()
        val late = assertInstanceOf(SculkFailure.OperationFailed::class.java, abandoned.single())
        assertInstanceOf(InterruptedException::class.java, late.cause)
    }

    @Test
    fun `a call that ignores the interrupt is reported when it finally returns`() = real {
        val release = CountDownLatch(1)

        val result = withBlockingCall("ping the server", 100.milliseconds, reporter) {
            while (release.count > 0) {
                try {
                    release.await()
                } catch (_: InterruptedException) {
                    // A client that swallows interrupts, as many do.
                }
            }
            "pong"
        }
        release.countDown()

        assertInstanceOf(SculkFailure.Timeout::class.java, result)
        awaitReport()
        val late = assertInstanceOf(SculkFailure.Timeout::class.java, abandoned.single())
        assertTrue(late.hint.orEmpty().contains("discarded"), late.hint)
    }

    @Test
    fun `a cancelled caller interrupts the call and nothing is reported`() = real {
        val running = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val waiting = async {
            withBlockingCall("validate", 60.seconds, reporter) {
                running.countDown()
                try {
                    Thread.sleep(60_000)
                } finally {
                    ended.countDown()
                }
            }
        }
        running.await()

        waiting.cancelAndJoin()

        assertTrue(ended.await(5, TimeUnit.SECONDS))
        Thread.sleep(100)
        assertEquals(emptyList<SculkFailure>(), abandoned.toList())
    }

    @Test
    fun `a timeout that is not positive is a wiring bug`() = real {
        assertThrows<IllegalArgumentException> { withBlockingCall("x", Duration.ZERO, reporter) { 1 } }
    }

    private fun awaitReport() {
        val deadline = TimeSource.Monotonic.markNow() + 5.seconds
        while (abandoned.isEmpty() && deadline.hasNotPassedNow()) Thread.sleep(10)
    }
}
