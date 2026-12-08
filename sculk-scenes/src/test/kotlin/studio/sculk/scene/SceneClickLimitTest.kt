package studio.sculk.scene

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.scene.SceneClick.Action.ATTACK
import studio.sculk.scene.SceneClick.Action.INTERACT
import studio.sculk.testkit.FakeClock
import studio.sculk.time.ClickLimiter
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class SceneClickLimitTest {
    private val clock = FakeClock()
    private val clicks = ClickLimiter<SceneClickKey>(clock)
    private val steve = UUID.randomUUID()
    private val button = UUID.randomUUID()

    private fun click(action: SceneClick.Action = INTERACT, cooldown: Duration = 200.milliseconds) =
        clicks.admits(steve, SceneClickKey(button, action), clickInterval(cooldown))

    @Test
    fun `clicks alternating hands inside the cooldown run the handler once`() {
        val admitted = (1..10).count {
            clock.advance(10.milliseconds)
            click()
        }
        assertEquals(1, admitted)
        clock.advance(200.milliseconds)
        assertTrue(click())
    }

    @Test
    fun `hits are held to the cooldown as uses are, each on its own`() {
        assertTrue(click(ATTACK))
        assertTrue(click(INTERACT))
        clock.advance(100.milliseconds)
        assertFalse(click(ATTACK))
        clock.advance(100.milliseconds)
        assertTrue(click(ATTACK))
    }

    @Test
    fun `a zero cooldown still counts the two events of one right click once`() {
        assertTrue(click(cooldown = Duration.ZERO))
        assertFalse(click(cooldown = Duration.ZERO))
        clock.advance(50.milliseconds)
        assertTrue(click(cooldown = Duration.ZERO))
    }

    @Test
    fun `a player the scene is hidden from is not among its viewers`() {
        assertFalse(Viewers(true, setOf(steve)).sees(steve))
        assertFalse(Viewers(false, emptySet()).sees(steve))
        assertTrue(Viewers(false, setOf(steve)).sees(steve))
    }
}
