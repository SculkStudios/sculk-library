@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.testing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal

class FaultsTest {
    private val all = Faults.Kind.entries.toSet()
    private val failure = SculkFailure.InvalidInput("row", "a row", "nothing")

    @Test
    fun `plans apply in order to matching operations of a kind the operation takes, each for its number of times`() {
        val faults = Faults("Fake", emptyMap())
        faults.dropNext(matching = "send")
        faults.failNext(failure, times = 2)

        assertSame(failure, faults.take("request a", setOf(Faults.Kind.FAIL))?.failure)
        assertEquals(Faults.Kind.DROP, faults.take("send a", all)?.kind)
        assertSame(failure, faults.take("send b", all)?.failure)
        assertNull(faults.take("send c", all))
        assertEquals(0, faults.pending)
    }

    @Test
    fun `a kind the fake cannot model is refused with its reason, and nonsense counts throw`() {
        val faults = Faults("FakeThing", mapOf(Faults.Kind.DROP to "it never loses anything"))

        val refused = assertThrows<IllegalArgumentException> { faults.dropNext() }
        assertEquals("FakeThing cannot inject drop: it never loses anything.", refused.message)
        assertThrows<IllegalArgumentException> { faults.timeOutNext(times = 0) }
    }

    @Test
    fun `clear forgets what was planned`() {
        val faults = Faults("Fake", emptyMap())
        faults.timeOutNext(times = 3)
        faults.clear()

        assertNull(faults.take("anything", all))
    }
}
