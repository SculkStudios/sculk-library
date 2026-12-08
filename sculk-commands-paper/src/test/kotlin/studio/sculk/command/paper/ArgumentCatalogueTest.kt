package studio.sculk.command.paper

import com.google.common.collect.Range
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.command

@OptIn(SculkExperimental::class)
class ArgumentCatalogueTest {
    @Test
    fun `a range keeps an open end open and includes both closed ends`() {
        val closed = NumberRange.of(Range.closed(1, 10))
        assertTrue(closed.includes(1) && closed.includes(10))
        assertFalse(closed.includes(11))
        assertEquals("1..10", closed.toString())
        val atMost = NumberRange.of(Range.atMost(3.0))
        assertEquals(null, atMost.min)
        assertTrue(atMost.includes(-1e9))
        assertEquals("5", NumberRange.of(Range.singleton(5)).toString())
    }

    @Test
    fun `the oldest Paper lacks the newer argument types, and declaring one says how to check first`() {
        // The unit tests compile and run against Paper 1.21.4, which has none of them.
        assertTrue(PaperArgumentFeature.entries.none { it.isAvailable })
        val refused = assertThrows<UnsupportedOperationException> { command("face") { angle("yaw") } }
        assertEquals(
            "This server's Paper has no ArgumentTypes.angle(); check PaperArgumentFeature.ANGLE.isAvailable before declaring the argument.",
            refused.message,
        )
    }
}
