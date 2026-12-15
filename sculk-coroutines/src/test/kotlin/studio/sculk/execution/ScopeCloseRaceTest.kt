@file:OptIn(SculkExperimental::class)

package studio.sculk.execution

import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Scopes closed from several threads at once, on real threads: a quit, the end of a round and the plugin's disable. */
@Timeout(60)
class ScopeCloseRaceTest {
    private val executor = PoolExecutor()
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val events = CopyOnWriteArrayList<String>()
    private val plugin = SculkScope.root("plugin", executor) { failures += it }

    @AfterEach
    fun stopThreads() = executor.stop()

    @Test
    fun `a quit overtaken by the plugin's close still saves once, before either store closes`() {
        plugin.resources.onClose { events += "database closed" }
        val player = session(plugin)
        player.onClose { events += "saved" }
        val quitting = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        // The quit has decided to close but not yet handed its save to a thread when the plugin starts to close.
        executor.whenAsked = {
            if (Thread.currentThread().name == QUIT) {
                quitting.countDown()
                stopped.await(1, TimeUnit.SECONDS)
            }
        }
        val quit = thread(name = QUIT) { player.close() }
        assertTrue(quitting.await(10, TimeUnit.SECONDS))
        plugin.close()
        stopped.countDown()
        quit.join()
        assertEquals(listOf("saved", "session closed", "database closed"), events)
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `the plugin's close waits for a quit that took its save but has not started it`() {
        plugin.resources.onClose { events += "database closed" }
        val player = session(plugin)
        player.onClose { events += "saved" }
        val taken = CountDownLatch(1)
        val start = CountDownLatch(1)
        executor.whenScheduling = {
            if (Thread.currentThread().name == QUIT) {
                taken.countDown()
                start.await()
            }
        }
        val quit = thread(name = QUIT) { player.close() }
        assertTrue(taken.await(10, TimeUnit.SECONDS))
        val stop = thread { plugin.close() }
        stop.join(200)
        assertEquals(emptyList<String>(), events, "nothing closes while the quit still owes its save")
        start.countDown()
        stop.join()
        quit.join()
        assertEquals(listOf("saved", "session closed", "database closed"), events)
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `a quit while the plugin's close runs the player's save leaves the session's resources open until it is done`() {
        plugin.resources.onClose { events += "database closed" }
        assertSaveOutlivesQuit(plugin)
    }

    @Test
    fun `a quit while a round's close runs the player's save leaves the session's resources open until it is done`() {
        val round = plugin.child("round")
        val closed = CountDownLatch(1)
        round.resources.onClose {
            events += "database closed"
            closed.countDown()
        }
        assertSaveOutlivesQuit(round) { closed.await() }
    }

    private fun assertSaveOutlivesQuit(owner: SculkScope, awaitClosed: () -> Unit = {}) {
        val player = session(owner)
        val saving = CountDownLatch(1)
        val finish = CountDownLatch(1)
        player.onClose {
            saving.countDown()
            runInterruptible { finish.await() }
            events += "saved"
        }
        val stop = thread { owner.close() }
        assertTrue(saving.await(10, TimeUnit.SECONDS))
        player.close()
        assertTrue(player.isClosed)
        assertEquals(emptyList<String>(), events, "the save still needs the session's resources")
        finish.countDown()
        stop.join()
        awaitClosed()
        assertEquals(listOf("saved", "session closed", "database closed"), events)
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `an action that closes a child whose own actions have run closes that child's resources at once`() {
        val player = session(plugin)
        player.onClose { events += "saved" }
        plugin.onClose {
            player.close()
            events += "plugin flushed"
        }
        plugin.close()
        assertEquals(listOf("saved", "session closed", "plugin flushed"), events)
    }

    @Test
    fun `a close from a coroutine already in Async runs the close actions on another thread instead of waiting for itself`() {
        plugin.resources.onClose { events += "database closed" }
        plugin.onClose { events += "saved" }
        val closed = CountDownLatch(1)
        val other = SculkScope.root("other", executor) { failures += it }
        val async = other.execution.dispatcher(ExecutionContext.Async)
        other.launch(async) {
            // Resumed inline on the same thread, so whatever it starts there waits until it suspends.
            launch(async) {
                plugin.close()
                closed.countDown()
            }
        }
        assertTrue(closed.await(5, TimeUnit.SECONDS), "the close waited for itself: $events")
        assertEquals(listOf("saved", "database closed"), events)
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `however a quit, a round's end and the plugin's close interleave, each save runs once and before any store it uses closes`() {
        repeat(ROUNDS) { round ->
            val plugin = SculkScope.root("plugin", executor) { failures += it }
            val database = AtomicBoolean(true)
            plugin.resources.onClose { database.set(false) }
            val match = plugin.child("match")
            val board = AtomicBoolean(true)
            match.resources.onClose { board.set(false) }
            val player = match.child("player")
            val session = AtomicBoolean(true)
            player.resources.onClose { session.set(false) }
            val saves = CopyOnWriteArrayList<String>()
            player.onClose {
                delayTicks(1)
                saves += "player ${session.get()} ${board.get()} ${database.get()}"
            }
            match.onClose { saves += "match ${board.get()} ${database.get()}" }
            val start = CyclicBarrier(3)
            val closers = listOf(player, match, plugin).map { scope ->
                thread {
                    start.await()
                    scope.close()
                }
            }
            closers.forEach(Thread::join)
            assertEquals(listOf("player true true true", "match true true"), saves, "round $round")
            assertFalse(session.get() || board.get() || database.get(), "round $round left a store open")
        }
        assertTrue(failures.isEmpty(), "$failures")
    }

    private fun session(owner: SculkScope): SculkScope = owner.child("player").also { player ->
        player.resources.onClose { events += "session closed" }
    }

    /** Every context on a pool of real threads, with hooks where a test holds a closing thread. */
    private class PoolExecutor : SculkExecutor {
        private val pool = Executors.newScheduledThreadPool(THREADS) { Thread(it).apply { isDaemon = true } }
        private val running = ThreadLocal.withInitial { false }

        @Volatile
        var whenAsked: () -> Unit = {}

        @Volatile
        var whenScheduling: () -> Unit = {}

        override val platform = "Pool"

        override val regionShift = SectionPosition.DEFAULT_SHIFT

        override fun supports(context: ExecutionContext): Boolean {
            whenAsked()
            return true
        }

        override fun owns(context: ExecutionContext): Boolean = running.get()

        override fun schedule(context: ExecutionContext, delayTicks: Int, work: SculkExecutor.Work): SculkHandle {
            whenScheduling()
            val task = Runnable {
                running.set(true)
                try {
                    work.run()
                } finally {
                    running.set(false)
                }
            }
            val future = pool.schedule(task, delayTicks.toLong(), TimeUnit.MILLISECONDS)
            return SculkHandle { future.cancel(false) }
        }

        override fun scheduleRepeating(
            context: ExecutionContext,
            delayTicks: Int,
            periodTicks: Int,
            work: SculkExecutor.Work,
        ): SculkHandle = throw UnsupportedOperationException("No scope under test repeats work.")

        fun stop() {
            pool.shutdownNow()
        }
    }

    private companion object {
        const val QUIT = "quit"
        const val ROUNDS = 500
        const val THREADS = 4
    }
}
