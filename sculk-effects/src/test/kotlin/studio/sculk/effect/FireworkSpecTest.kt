package studio.sculk.effect

import org.bukkit.Color
import org.bukkit.FireworkEffect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow

class FireworkSpecTest {
    @Test
    fun `a configured firework reads its shape, colours, fade, flicker, trail and power`() {
        val spec = FireworkSpec.parse("ball_large #ff5555,gold fade=white trail flicker; star aqua power=2").getOrThrow()
        assertEquals(2, spec.power)
        assertEquals(
            listOf(
                FireworkBurst(
                    FireworkEffect.Type.BALL_LARGE,
                    listOf(Color.fromRGB(0xff5555), Color.fromRGB(0xffaa00)),
                    listOf(Color.fromRGB(0xffffff)),
                    flicker = true,
                    trail = true,
                ),
                FireworkBurst(FireworkEffect.Type.STAR, listOf(Color.fromRGB(0x55ffff))),
            ),
            spec.bursts,
        )
    }

    @Test
    fun `a firework without a power flies with power one and Minecraft's shape names are understood`() {
        val spec = FireworkSpec.parse("large_ball red").getOrThrow()
        assertEquals(1, spec.power)
        assertEquals(FireworkEffect.Type.BALL_LARGE, spec.bursts.single().shape)
    }

    @Test
    fun `a firework a parse reads back equals the one built in code`() {
        assertEquals(
            FireworkSpec.of(FireworkEffect.Type.CREEPER, Color.fromRGB(0x55ff55)),
            FireworkSpec.parse("creeper green").getOrThrow(),
        )
    }

    @Test
    fun `a malformed firework fails saying what was expected`() {
        val malformed =
            listOf("", "square red", "ball", "ball #12345", "ball red fade=", "ball red sparkle", "ball red power=200", "power=2")
        for (text in malformed) {
            assertInstanceOf(SculkFailure.InvalidInput::class.java, FireworkSpec.parse(text), text)
        }
    }

    @Test
    fun `a burst needs a colour and a firework a burst and a power Minecraft accepts`() {
        assertThrows<IllegalArgumentException> { FireworkBurst(FireworkEffect.Type.BALL, emptyList()) }
        assertThrows<IllegalArgumentException> { FireworkSpec(emptyList()) }
        assertThrows<IllegalArgumentException> { FireworkSpec.of(FireworkEffect.Type.BALL, Color.RED).withPower(128) }
    }

    @Test
    fun `a burst compiles to the Bukkit effect it describes`() {
        val effect = FireworkBurst(FireworkEffect.Type.BURST, listOf(Color.RED), listOf(Color.BLUE), flicker = true).toEffect()
        assertEquals(FireworkEffect.Type.BURST, effect.type)
        assertEquals(listOf(Color.RED), effect.colors)
        assertEquals(listOf(Color.BLUE), effect.fadeColors)
        assertTrue(effect.hasFlicker())
    }
}
