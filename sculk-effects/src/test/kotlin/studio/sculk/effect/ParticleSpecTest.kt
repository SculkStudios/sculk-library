package studio.sculk.effect

import org.bukkit.Color
import org.bukkit.Particle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow

/** Particle specs: which data fits which particle, colour changes, and names read from configuration. */
class ParticleSpecTest {
    @Test
    fun `a particle takes only the kind of data Paper gives it`() {
        ParticleSpec.of(Particle.FLAME)
        assertThrows<IllegalArgumentException> { ParticleSpec.of(Particle.DUST) }
        assertThrows<IllegalArgumentException> { ParticleSpec(Particle.FLAME, ParticleData.Dust(Color.RED)) }
        assertThrows<IllegalArgumentException> { ParticleSpec(Particle.DUST, ParticleData.Colored(Color.RED)) }
        assertThrows<IllegalArgumentException> { ParticleSpec(Particle.DUST, ParticleData.Other(1.5f)) }
        ParticleSpec(Particle.SCULK_CHARGE, ParticleData.Other(0.5f))
    }

    @Test
    fun `typed sculk and trail data fit only their own particles`() {
        val at = org.bukkit.Location(null, 1.0, 2.0, 3.0)
        assertEquals(Particle.TRAIL, ParticleSpec.trail(at, Color.AQUA, 20).particle)
        assertEquals(Particle.VIBRATION, ParticleSpec.vibration(at, 10).particle)
        assertEquals(5, ParticleSpec.shriek(5).bukkitData())
        assertEquals(0.5f, ParticleSpec.sculkCharge(0.5f).bukkitData())
        assertThrows<IllegalArgumentException> { ParticleSpec(Particle.SCULK_CHARGE, ParticleData.Shriek(1)) }
        assertThrows<IllegalArgumentException> { ParticleSpec(Particle.FLAME, ParticleData.Trail(at, Color.RED, 5)) }
        assertThrows<IllegalArgumentException> { ParticleData.Vibration(at, 0) }
        assertThrows<IllegalArgumentException> { ParticleData.Shriek(-1) }
    }

    @Test
    fun `a trail keeps its own copy of its target`() {
        val at = org.bukkit.Location(null, 1.0, 2.0, 3.0)
        val trail = ParticleData.Trail(at, Color.RED, 5)
        at.x = 9.0
        assertEquals(1.0, trail.target.x)
        assertEquals(trail, ParticleData.Trail(org.bukkit.Location(null, 1.0, 2.0, 3.0), Color.RED, 5))
    }

    @Test
    fun `dust stays within the sizes Minecraft draws`() {
        ParticleSpec.dust(Color.RED, 4f)
        assertThrows<IllegalArgumentException> { ParticleSpec.dust(Color.RED, 0f) }
        assertThrows<IllegalArgumentException> { ParticleSpec.dustTransition(Color.RED, Color.BLUE, 4.5f) }
    }

    @Test
    fun `spawn parameters are checked and a point costs its count, at least one`() {
        assertThrows<IllegalArgumentException> { ParticleSpec.of(Particle.FLAME).with(count = -1) }
        assertThrows<IllegalArgumentException> { ParticleSpec.of(Particle.FLAME).with(speed = Double.NaN) }
        assertEquals(1, ParticleSpec.of(Particle.FLAME).with(count = 0).particlesPerPoint)
        assertEquals(5, ParticleSpec.of(Particle.FLAME).with(count = 5).particlesPerPoint)
    }

    @Test
    fun `recolouring changes dust and coloured particles and refuses the rest`() {
        val red = ParticleSpec.dust(Color.RED, 2f).with(count = 3)
        val blue = red.recolored(0xFF0000FF.toInt())
        assertEquals(ParticleData.Dust(Color.BLUE, 2f), blue.data)
        assertEquals(3, blue.count)
        val fading = ParticleSpec.dustTransition(Color.RED, Color.GREEN).recolored(0xFF0000FF.toInt()).data
        assertEquals(ParticleData.DustTransition(Color.BLUE, Color.GREEN), fading)
        assertTrue(red.isColored)
        assertFalse(ParticleSpec.of(Particle.FLAME).isColored)
        assertThrows<IllegalArgumentException> { ParticleSpec.of(Particle.FLAME).recolored(0) }
    }

    @Test
    fun `specs with the same particle, data and parameters are equal`() {
        assertEquals(ParticleSpec.dust(Color.RED), ParticleSpec.dust(Color.RED))
        assertEquals(ParticleData.Block.of("minecraft:stone"), ParticleData.Block.of(" minecraft:stone "))
        assertThrows<IllegalArgumentException> { ParticleData.Block.of(" ") }
    }

    @Test
    fun `a particle name from configuration resolves with or without its namespace`() {
        assertEquals(Particle.FLAME, ParticleSpec.parse("flame").getOrThrow().particle)
        assertEquals(Particle.END_ROD, ParticleSpec.parse(" Minecraft:End_Rod ").getOrThrow().particle)
    }

    @Test
    fun `a malformed, missing or data-hungry particle name is invalid input`() {
        assertTrue(ParticleSpec.parse("not a key!") is SculkFailure.InvalidInput)
        val missing = ParticleSpec.parse("minecraft:no_such_particle")
        assertTrue(missing is SculkFailure.InvalidInput && missing.hint?.contains("newer Minecraft") == true)
        val dust = ParticleSpec.parse("dust")
        assertTrue(dust is SculkFailure.InvalidInput && dust.hint?.contains("ParticleSpec.dust") == true)
    }
}
