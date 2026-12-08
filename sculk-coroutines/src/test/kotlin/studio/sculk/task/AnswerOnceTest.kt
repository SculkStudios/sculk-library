@file:OptIn(SculkExperimental::class)

package studio.sculk.task

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class AnswerOnceTest {
    @Test
    fun `the first of an answer and a cancellation settles it and every later one is refused`() {
        val ask = AnswerOnce<String>()
        assertTrue(ask.answer("Steve"))
        assertFalse(ask.cancel(Answer.Reason.LEFT))
        assertFalse(ask.answer("Alex"))
        assertTrue(ask.isSettled)
    }

    @Test
    fun `a waiting caller resumes with how it was settled`() = runTest {
        val ask = AnswerOnce<String>()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { ask.await() }
        ask.cancel(Answer.Reason.REPLACED)
        assertEquals(Answer.Cancelled(Answer.Reason.REPLACED), waiting.await())
        assertNull(waiting.await().getOrNull())
    }

    @Test
    fun `cancelling the caller settles the ask as closed and takes the question away once`() = runTest {
        val ask = AnswerOnce<String>()
        var dismissed = 0
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { ask.await { dismissed++ } }
        waiting.cancel()
        assertThrows<CancellationException> { waiting.await() }
        assertEquals(1, dismissed)
        assertFalse(ask.answer("too late"), "an answer after the caller gave up runs nothing")
    }

    @Test
    fun `a caller cancelled after the answer arrived does not dismiss what was answered`() = runTest {
        val ask = AnswerOnce<String>()
        ask.answer("Steve")
        var dismissed = 0
        assertEquals(Answer.Given("Steve"), ask.await { dismissed++ })
        assertEquals(0, dismissed)
    }

    @Test
    fun `racing answers from many threads settle it exactly once`() {
        repeat(200) {
            val ask = AnswerOnce<Int>()
            val start = CyclicBarrier(4)
            val won = AtomicInteger()
            List(4) { index ->
                thread {
                    start.await()
                    val settled = if (index % 2 == 0) ask.answer(index) else ask.cancel(Answer.Reason.CLOSED)
                    if (settled) won.incrementAndGet()
                }
            }.forEach(Thread::join)
            assertEquals(1, won.get())
        }
    }
}
