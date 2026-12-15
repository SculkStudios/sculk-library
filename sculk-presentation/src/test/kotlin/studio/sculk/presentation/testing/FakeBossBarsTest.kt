@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation.testing

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration.Companion.seconds

class FakeBossBarsTest {
    private val bars = FakeBossBars()

    @Test
    fun `a bar shown for a duration closes when the clock reaches it`() {
        val bar = bars.show("Votes", 1.seconds)
        bars.advance(19)
        assertTrue(bar.isOpen)
        bars.advance(1)
        assertFalse(bar.isOpen)
    }

    @Test
    fun `expiring a bar again restarts its time from the current tick`() {
        val bar = bars.show("Votes", 1.seconds)
        bars.advance(15)
        bar.expireAfter(1.seconds)
        bars.advance(15)
        assertTrue(bar.isOpen)
        bars.advance(5)
        assertFalse(bar.isOpen)
    }
}
