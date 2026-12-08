@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.registry.RegistryNames
import studio.sculk.registry.UnknownEntry
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class StatusEffectsTest {
    private val effects = RegistryNames.of(
        Key.key("minecraft:mob_effect"),
        listOf("speed", "strength", "night_vision", "slowness").map { Key.key("minecraft", it) },
    )
    private val speed = Key.key("minecraft:speed")

    private fun parse(text: String) = StatusEffects.parse(text) { effects }

    @Test
    fun `a name, a duration and a level make an effect, the level counting from one`() {
        assertEquals(StatusEffect(speed, 30.seconds, amplifier = 1), parse("speed 30s 2").getOrThrow())
        assertEquals(StatusEffect(speed, 2.minutes, amplifier = 2), parse("speed 2m III").getOrThrow())
        assertEquals(StatusEffect(speed, 5000.milliseconds), parse("speed 100t").getOrThrow())
    }

    @Test
    fun `XPotion's comma form and Bukkit's old names read the same`() {
        assertEquals(StatusEffect(Key.key("minecraft:strength"), 60.seconds), parse("INCREASE_DAMAGE, 60, 1").getOrThrow())
    }

    @Test
    fun `flags and infinite durations round-trip through write`() {
        val effect = parse("night_vision infinite ambient hidden no-icon").getOrThrow()
        assertEquals(
            StatusEffect(Key.key("minecraft:night_vision"), Duration.INFINITE, 0, ambient = true, particles = false, icon = false),
            effect,
        )
        listOf(effect, StatusEffect(speed, 1.5.seconds, 4), StatusEffect(speed, 30.seconds)).forEach {
            assertEquals(it, parse(StatusEffects.write(it)).getOrThrow(), StatusEffects.write(it))
        }
        assertEquals("minecraft:speed 30s 2", StatusEffects.write(StatusEffect(speed, 30.seconds, 1)))
    }

    @Test
    fun `missing durations, bad levels and unknown names are refused`() {
        assertTrue(parse("speed") is SculkFailure.InvalidInput)
        assertTrue(parse("speed 30s 0") is SculkFailure.InvalidInput)
        assertTrue(parse("speed 30s 2 sparkly") is SculkFailure.InvalidInput)
        assertTrue(parse("speed 1t2") is SculkFailure.InvalidInput)
        val typo = parse("sped 30s") as UnknownEntry
        assertTrue(speed in typo.suggestions, typo.describe())
    }
}
