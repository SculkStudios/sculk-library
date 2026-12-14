package studio.sculk.effect.testing

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.Color
import org.bukkit.FireworkEffect
import org.bukkit.Location
import org.bukkit.Particle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.effect.FireworkSpec
import studio.sculk.effect.Fixtures
import studio.sculk.effect.Origin
import studio.sculk.effect.ParticleSpec
import studio.sculk.effect.PostEffect
import studio.sculk.effect.Shape
import studio.sculk.effect.SoundCue
import studio.sculk.effect.Viewers
import studio.sculk.effect.WaypointSpec
import studio.sculk.effect.WaypointStyle
import studio.sculk.effect.emitter
import studio.sculk.getOrThrow

/** The fake: it keeps what is asked of it, fails as the real one does, and refuses what it cannot know. */
class FakeEffectsTest {
    private val alex = Fixtures.player("Alex")

    @Test
    fun `emitters and cues are kept in order with what they were asked to do`() {
        val effects = FakeEffects()
        val spec = emitter(Shape.circle(1.0), ParticleSpec.of(Particle.FLAME))
        val first = effects.emit(spec, Origin.following(alex), Viewers.only(alex))
        val cue = SoundCue.of(Sound.sound(Key.key("entity.experience_orb.pickup"), Sound.Source.PLAYER, 1f, 1f))
        effects.play(cue, alex)
        assertEquals(listOf(spec), effects.emitted.map { it.spec })
        assertEquals(alex.uniqueId, effects.played.single().player)
        first.close()
        assertTrue(effects.emitted.single().isClosed)
        assertTrue(effects.emitters.isEmpty())
    }

    @Test
    fun `fireworks are kept with where they went off and whether they burst in place`() {
        val effects = FakeEffects()
        val spec = FireworkSpec.of(FireworkEffect.Type.STAR, Color.ORANGE)
        val place = Location(null, 1.0, 64.0, 2.0)
        val launched = effects.launch(spec, place)
        effects.burst(spec.withPower(0), place)
        place.y = 0.0
        assertEquals(listOf(false, true), effects.fireworks.map { it.burst })
        assertEquals(64.0, effects.fireworks.first().at.y)
        launched.close()
        assertTrue(effects.fireworks.first().isClosed)
        assertFalse(effects.fireworks.last().isClosed)
    }

    @Test
    fun `the fake refuses to say whether an effect still runs or what the budget allows`() {
        val effects = FakeEffects()
        val emitter = effects.emit(emitter(Shape.POINT, ParticleSpec.of(Particle.FLAME)), Origin.following(alex))
        assertThrows<UnsupportedOperationException> { emitter.isRunning }
        assertThrows<UnsupportedOperationException> { effects.remainingBudget(alex) }
    }

    @Test
    fun `post effects are kept per player until their handle closes`() {
        val effects = FakeEffects()
        val handle = effects.postEffects.show(alex, PostEffect.INVERT).getOrThrow()
        effects.postEffects.show(alex, PostEffect.INVERT).getOrThrow()
        assertEquals(listOf(PostEffect.INVERT), effects.postEffects.shownTo(alex))
        handle.close()
        handle.close()
        assertEquals(listOf(PostEffect.INVERT), effects.postEffects.shownTo(alex))
        effects.postEffects.clear(alex)
        assertTrue(effects.postEffects.shownTo(alex).isEmpty())
    }

    @Test
    fun `a server without post effects or waypoints fails with an unsupported capability`() {
        val effects = FakeEffects(postEffectsAvailable = false, waypointsAvailable = false)
        assertFalse(effects.postEffects.isAvailable)
        assertTrue(effects.postEffects.show(alex, PostEffect.CREEPER) is SculkFailure.UnsupportedCapability)
        assertTrue(effects.waypoints.show(Fixtures.entity()) is SculkFailure.UnsupportedCapability)
        assertTrue(effects.waypoints.hide(alex) is SculkFailure.UnsupportedCapability)
    }

    @Test
    fun `hiding an entity wins over showing it, until the last hide closes`() {
        val effects = FakeEffects()
        val marker = Fixtures.entity()
        val red = WaypointSpec(WaypointStyle.BOWTIE, Color.RED)
        val shown = effects.waypoints.show(marker, red).getOrThrow()
        assertEquals(red, effects.waypoints.shownAs(marker.uniqueId))
        val first = effects.waypoints.hide(marker).getOrThrow()
        val second = effects.waypoints.hide(marker).getOrThrow()
        first.close()
        assertNull(effects.waypoints.shownAs(marker.uniqueId))
        second.close()
        assertEquals(red, effects.waypoints.shownAs(marker.uniqueId))
        shown.close()
        assertNull(effects.waypoints.shownAs(marker.uniqueId))
    }
}
