package studio.sculk.scene

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.scene.SceneClick.Action.ATTACK
import studio.sculk.scene.SceneClick.Action.INTERACT
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class ClickGateTest {
    private var now = 0L
    private val gate = ClickGate { now }
    private val steve = UUID.randomUUID()
    private val button = UUID.randomUUID()
    private val everyone = Viewers(true, emptySet())

    private fun click(action: SceneClick.Action = INTERACT, cooldown: Duration = 200.milliseconds, viewers: Viewers = everyone) =
        gate.admit(steve, viewers, button, action, cooldown)

    private fun advance(millis: Long) {
        now += millis * 1_000_000
    }

    @Test
    fun `clicks alternating hands inside the cooldown run the handler once`() {
        val admitted = (1..10).count {
            advance(10)
            click()
        }
        assertEquals(1, admitted)
        advance(200)
        assertTrue(click())
    }

    @Test
    fun `hits are held to the cooldown as uses are, each on its own`() {
        assertTrue(click(ATTACK))
        assertTrue(click(INTERACT))
        advance(100)
        assertFalse(click(ATTACK))
        advance(100)
        assertTrue(click(ATTACK))
    }

    @Test
    fun `a zero cooldown still counts the two events of one right click once`() {
        assertTrue(click(cooldown = Duration.ZERO))
        assertFalse(click(cooldown = Duration.ZERO))
        advance(50)
        assertTrue(click(cooldown = Duration.ZERO))
    }

    @Test
    fun `a player the scene is hidden from never clicks it`() {
        assertFalse(click(viewers = Viewers(true, setOf(steve))))
        assertFalse(click(viewers = Viewers(false, emptySet())))
        assertTrue(click(viewers = Viewers(false, setOf(steve))))
    }
}
