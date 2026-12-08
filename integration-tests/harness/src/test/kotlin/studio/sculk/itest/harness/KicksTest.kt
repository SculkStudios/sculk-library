package studio.sculk.itest.harness

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KicksTest {
    @Test
    fun `without a kick event only the clients exact reason passes`() {
        assertTrue(kickedWith("Go away", "Go away", null).first)
        assertFalse(kickedWith("Go away", END_OF_STREAM, null).first)
        assertFalse(kickedWith("Go away", "Something else", null).first)
    }

    @Test
    fun `a matching kick event lets a closed socket stand in for the clients reason`() {
        assertTrue(kickedWith("Go away", "Go away", "Go away").first)
        assertTrue(kickedWith("Go away", END_OF_STREAM, "Go away").first)
    }

    @Test
    fun `a kick event with the wrong reason or a client with another reason fails`() {
        assertFalse(kickedWith("Go away", END_OF_STREAM, "Something else").first)
        assertFalse(kickedWith("Go away", "Go away", "Something else").first)
        assertFalse(kickedWith("Go away", "Something else", "Go away").first)
    }
}
