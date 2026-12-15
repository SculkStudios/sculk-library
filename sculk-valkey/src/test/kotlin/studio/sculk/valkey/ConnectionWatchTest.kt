package studio.sculk.valkey

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionWatchTest {
    private class Socket {
        var closed = false
    }

    @Test
    fun `listeners run once every dropped connection is back and never at the first connection`() = runTest {
        val watch = ConnectionWatch(backgroundScope) { throw AssertionError(it.message) }
        val runs = AtomicInteger()
        watch.listen { runs.incrementAndGet() }
        val keys = Socket()
        val pubSub = Socket()
        watch.connected(keys)
        watch.connected(pubSub)
        runCurrent()
        assertEquals(0, runs.get())

        watch.disconnected(keys) { keys.closed }
        watch.disconnected(pubSub) { pubSub.closed }
        assertTrue(watch.isDown())
        watch.connected(keys)
        runCurrent()
        assertTrue(watch.isDown(), "the other connection is still down")
        assertEquals(0, runs.get())
        watch.connected(pubSub)
        runCurrent()
        assertFalse(watch.isDown())
        assertEquals(1, runs.get())
    }

    @Test
    fun `a connection closed on purpose is not waited for`() = runTest {
        val watch = ConnectionWatch(backgroundScope) { throw AssertionError(it.message) }
        val socket = Socket().apply { closed = true }
        watch.disconnected(socket) { socket.closed }
        assertFalse(watch.isDown())

        val dropped = Socket()
        watch.disconnected(dropped) { dropped.closed }
        assertTrue(watch.isDown())
        dropped.closed = true
        assertFalse(watch.isDown(), "closed while it was down, it will never come back")
    }

    @Test
    fun `a listener that throws is reported and the others still run`() = runTest {
        val reported = CopyOnWriteArrayList<SculkFailure>()
        val watch = ConnectionWatch(backgroundScope) { reported += it }
        val runs = AtomicInteger()
        watch.listen { error("resync failed") }
        watch.listen { runs.incrementAndGet() }
        val removed = watch.listen { runs.incrementAndGet() }
        removed.close()
        val socket = Socket()
        watch.disconnected(socket) { socket.closed }
        watch.connected(socket)
        runCurrent()
        assertEquals(1, runs.get())
        val failed = assertInstanceOf(SculkFailure.OperationFailed::class.java, reported.single())
        assertInstanceOf(IllegalStateException::class.java, failed.cause)
    }
}
