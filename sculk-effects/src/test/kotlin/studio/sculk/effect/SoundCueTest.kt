package studio.sculk.effect

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Sound cues: order, relative timing, joining cues, and how far a sound carries. */
class SoundCueTest {
    private val chime = Key.key("block.note_block.chime")

    @Test
    fun `steps play in tick order, ties in the order they were added`() {
        val cue = soundCue {
            at(10, chime, pitch = 2f)
            at(0, chime, pitch = 1f)
            at(10, chime, pitch = 1.5f)
        }
        assertEquals(listOf(0, 10, 10), cue.steps.map { it.tick })
        assertEquals(listOf(1f, 2f, 1.5f), cue.steps.map { it.sound.pitch() })
        assertEquals(10, cue.durationTicks)
    }

    @Test
    fun `after counts from the latest sound added so far`() {
        val cue = soundCue {
            at(5, chime)
            after(4, chime)
            after(0, chime)
            after(6, chime)
        }
        assertEquals(listOf(5, 9, 9, 15), cue.steps.map { it.tick })
    }

    @Test
    fun `a cue played after another starts once the first has finished, plus the gap`() {
        val first = soundCue {
            at(0, chime)
            at(8, chime)
        }
        val joined = first.then(SoundCue.of(Sound.sound(chime, Sound.Source.MASTER, 1f, 1f)), gapTicks = 2)
        assertEquals(listOf(0, 8, 10), joined.steps.map { it.tick })
    }

    @Test
    fun `a sound carries sixteen blocks, further only when louder than one`() {
        assertEquals(16.0, SoundStep(0, Sound.sound(chime, Sound.Source.MASTER, 0.3f, 1f)).audibleRange)
        assertEquals(48.0, SoundStep(0, Sound.sound(chime, Sound.Source.MASTER, 3f, 1f)).audibleRange)
    }

    @Test
    fun `a fixed range decides how far a sound carries, whatever its volume`() {
        assertEquals(64.0, SoundStep(0, Sound.sound(chime, Sound.Source.MASTER, 0.3f, 1f), range = 64f).audibleRange)
        assertEquals(8.0, soundCue { at(0, chime, volume = 3f, range = 8f) }.steps.single().audibleRange)
        assertThrows<IllegalArgumentException> { SoundStep(0, Sound.sound(chime, Sound.Source.MASTER, 1f, 1f), range = 0f) }
        assertThrows<IllegalArgumentException> { SoundStep(0, Sound.sound(chime, Sound.Source.MASTER, 1f, 1f), range = Float.NaN) }
    }

    @Test
    fun `negative ticks, volumes and pitches and empty cues are refused`() {
        assertThrows<IllegalArgumentException> { SoundStep(-1, Sound.sound(chime, Sound.Source.MASTER, 1f, 1f)) }
        assertThrows<IllegalArgumentException> { soundCue { at(0, chime, volume = -1f) } }
        assertThrows<IllegalArgumentException> { soundCue { at(0, chime, pitch = 0f) } }
        assertThrows<IllegalArgumentException> { soundCue { } }
        val single = SoundCue.of(Sound.sound(chime, Sound.Source.MASTER, 1f, 1f))
        assertThrows<IllegalArgumentException> { single.then(single, gapTicks = -1) }
    }
}
