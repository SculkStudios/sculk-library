package studio.sculk.effect

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import studio.sculk.annotation.SculkExperimental

/** One [sound] of a cue, played [tick] ticks after the cue starts. */
@SculkExperimental
public data class SoundStep(public val tick: Int, public val sound: Sound) {
    init {
        require(tick >= 0) { "a sound plays at tick zero or later, not $tick" }
        require(sound.volume().isFinite() && sound.volume() >= 0f) { "a sound's volume is zero or more, not ${sound.volume()}" }
        require(sound.pitch().isFinite() && sound.pitch() > 0f) { "a sound's pitch is above zero, not ${sound.pitch()}" }
    }

    /**
     * How far away a player hears it at a place, in blocks: 16, or 16 times the volume above 1, as
     * Minecraft measures it.
     */
    public val audibleRange: Double get() = AUDIBLE_BLOCKS * maxOf(sound.volume(), 1f)

    @SculkExperimental
    public companion object {
        /** How far a sound at volume 1 or less is heard. */
        public const val AUDIBLE_BLOCKS: Double = 16.0
    }
}

/**
 * Adventure sounds timed in ticks: a jingle, a countdown, a rising chord. Immutable; [steps] are in
 * the order they play, steps at the same tick in the order they were added. Minecraft clamps pitch
 * to 0.5 to 2 on the client, and a sound key may name a resource-pack sound.
 *
 * ```kotlin
 * val levelUp = soundCue {
 *     at(0, Sound.sound(Key.key("block.note_block.chime"), Sound.Source.PLAYER, 1f, 1.0f))
 *     after(4, Key.key("block.note_block.chime"), pitch = 1.26f)
 *     after(4, Key.key("block.note_block.chime"), pitch = 1.5f)
 * }
 * ```
 */
@SculkExperimental
public class SoundCue private constructor(steps: List<SoundStep>) {
    public val steps: List<SoundStep> = steps.sortedBy { it.tick }

    init {
        require(this.steps.isNotEmpty()) { "a sound cue has at least one sound" }
        require(this.steps.size <= MAX_STEPS) { "a sound cue has at most $MAX_STEPS sounds, not ${this.steps.size}" }
    }

    /** The tick of the last sound. */
    public val durationTicks: Int get() = steps.last().tick

    /** This cue followed by [next], which starts [gapTicks] after this cue's last sound. */
    public fun then(next: SoundCue, gapTicks: Int = 0): SoundCue {
        require(gapTicks >= 0) { "a gap is zero ticks or more, not $gapTicks" }
        val start = durationTicks + gapTicks
        return SoundCue(steps + next.steps.map { it.copy(tick = it.tick + start) })
    }

    override fun equals(other: Any?): Boolean = other is SoundCue && other.steps == steps

    override fun hashCode(): Int = steps.hashCode()

    override fun toString(): String = "SoundCue(${steps.size} sounds over $durationTicks ticks)"

    @SculkExperimental
    public companion object {
        /** The most sounds one cue may hold. */
        public const val MAX_STEPS: Int = 256

        /** A cue of the one [sound], at once. */
        public fun of(sound: Sound): SoundCue = SoundCue(listOf(SoundStep(0, sound)))

        /** A cue of [steps]. Throws [IllegalArgumentException] for none, or more than [MAX_STEPS]. */
        public fun of(steps: List<SoundStep>): SoundCue = SoundCue(steps)
    }
}

/** Builds a [SoundCue]; see [soundCue]. */
@SculkExperimental
@EffectDsl
public class SoundCueBuilder internal constructor() {
    private val steps = ArrayList<SoundStep>()
    private var last = 0

    /** Plays [sound] at [tick]. */
    public fun at(tick: Int, sound: Sound) {
        steps += SoundStep(tick, sound)
        last = maxOf(last, tick)
    }

    /** Plays the sound [key] at [tick], from [source], at [volume] and [pitch]. */
    public fun at(tick: Int, key: Key, source: Sound.Source = Sound.Source.MASTER, volume: Float = 1f, pitch: Float = 1f) {
        at(tick, Sound.sound(key, source, volume, pitch))
    }

    /** Plays [sound] [ticks] after the latest sound added so far. */
    public fun after(ticks: Int, sound: Sound) {
        require(ticks >= 0) { "a sound follows zero ticks or more later, not $ticks" }
        at(last + ticks, sound)
    }

    /** Plays the sound [key] [ticks] after the latest sound added so far. */
    public fun after(ticks: Int, key: Key, source: Sound.Source = Sound.Source.MASTER, volume: Float = 1f, pitch: Float = 1f) {
        after(ticks, Sound.sound(key, source, volume, pitch))
    }

    internal fun build(): SoundCue = SoundCue.of(steps)
}

/** Declares a [SoundCue]. */
@SculkExperimental
public fun soundCue(build: SoundCueBuilder.() -> Unit): SoundCue = SoundCueBuilder().apply(build).build()
