package studio.sculk.effect

import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.Registries
import studio.sculk.registry.RegistryNames
import java.util.Locale

/**
 * One [sound] of a cue, played [tick] ticks after the cue starts. A [range] fixes how far away it is
 * heard, in blocks, whatever its volume: Paper 26.4 sends it as an inline sound event that carries the
 * range. Older servers send it at the volume that reaches as far, so it plays at full loudness there.
 */
@SculkExperimental
public data class SoundStep(public val tick: Int, public val sound: Sound, public val range: Float? = null) {
    init {
        require(range == null || (range.isFinite() && range > 0f)) { "a sound's range is above zero blocks, not $range" }
        require(tick >= 0) { "a sound plays at tick zero or later, not $tick" }
        require(sound.volume().isFinite() && sound.volume() >= 0f) { "a sound's volume is zero or more, not ${sound.volume()}" }
        require(sound.pitch().isFinite() && sound.pitch() > 0f) { "a sound's pitch is above zero, not ${sound.pitch()}" }
    }

    /**
     * How far away a player hears it at a place, in blocks: its [range], or else 16, or 16 times the
     * volume above 1, as Minecraft measures it.
     */
    public val audibleRange: Double get() = range?.toDouble() ?: (AUDIBLE_BLOCKS * maxOf(sound.volume(), 1f))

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

        /**
         * The cue [text] describes, one sound or several separated by `;`, as configuration writes it:
         *
         * `entity.player.levelup 1 1.2` · `ENTITY_PLAYER_LEVELUP, 0.5, 2` · `block.note_block.chime player +4 ~48`
         *
         * Each sound is a name, then optionally its volume and pitch, a [Sound.Source] such as
         * `player` (default `master`), when it plays: `@10` at tick 10, `+4` four ticks after the
         * sound before it, and `~48` for a [SoundStep.range] of 48 blocks. Names go through `Registries.parse`, so XSound's constants, legacy Bukkit
         * names and close misspellings with a suggestion all work; a key in a namespace other than
         * `minecraft` is taken as a resource-pack sound. Reads the server's sound registry, so a server
         * must be running. An [SculkFailure.InvalidInput] names the first part that is wrong.
         */
        public fun parse(text: String): SculkResult<SoundCue> = parse(text.split(';'))

        /** The cue the [lines] describe, one sound per line as [parse] reads them, such as a `sounds:` list in configuration. */
        public fun parse(lines: List<String>): SculkResult<SoundCue> = parse(lines) { Registries.names(RegistryKey.SOUND_EVENT) }

        internal fun parse(lines: List<String>, names: () -> RegistryNames): SculkResult<SoundCue> {
            val steps = ArrayList<SoundStep>()
            var last = 0
            for (line in lines.filter { it.isNotBlank() }) {
                val tokens = line.split(',', ' ', '\t').filter { it.isNotEmpty() }
                val key = when (val resolved = soundKey(tokens.first(), names)) {
                    is SculkResult.Success -> resolved.value
                    is SculkFailure -> return resolved
                }
                val numbers = ArrayList<Float>()
                var source = Sound.Source.MASTER
                var tick: Int? = null
                var range: Float? = null
                for (token in tokens.drop(1)) {
                    val lower = token.lowercase(Locale.ROOT)
                    val sourceNamed = Sound.Source.NAMES.value(lower)
                    when {
                        sourceNamed != null -> source = sourceNamed

                        lower.startsWith("@") -> tick = lower.drop(1).toIntOrNull()?.takeIf { it >= 0 } ?: return invalid(line, "'$token'")

                        lower.startsWith("+") ->
                            tick =
                                lower.drop(1).toIntOrNull()?.takeIf { it >= 0 }?.let { last + it } ?: return invalid(line, "'$token'")

                        lower.startsWith("~") ->
                            range = lower.drop(1).toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return invalid(line, "'$token'")

                        else -> numbers += lower.toFloatOrNull()?.takeIf { it.isFinite() } ?: return invalid(line, "'$token'")
                    }
                }
                if (numbers.size > 2) return invalid(line, "more than a volume and a pitch")
                val volume = numbers.getOrElse(0) { 1f }
                val pitch = numbers.getOrElse(1) { 1f }
                if (volume < 0f || pitch <= 0f) return invalid(line, "volume $volume and pitch $pitch")
                val at = tick ?: last
                steps += SoundStep(at, Sound.sound(key, source, volume, pitch), range)
                last = maxOf(last, at)
            }
            if (steps.isEmpty()) return SculkFailure.InvalidInput("sound", "at least one sound", "nothing")
            if (steps.size > MAX_STEPS) return SculkFailure.InvalidInput("sound", "at most $MAX_STEPS sounds", "${steps.size}")
            return SculkResult.success(SoundCue(steps))
        }

        private fun soundKey(text: String, names: () -> RegistryNames): SculkResult<Key> {
            val lower = text.lowercase(Locale.ROOT)
            if (':' in lower && !lower.startsWith("minecraft:") && Key.parseable(lower)) return SculkResult.success(Key.key(lower))
            return names().resolve(text)
        }

        private fun invalid(line: String, received: String): SculkFailure = SculkFailure.InvalidInput(
            "sound '${line.trim()}'",
            "a sound name, then a volume, a pitch, a source such as player, @tick or +ticks, and ~range",
            received,
        )
    }

    /** One line per sound, as [parse] reads them back: `minecraft:block.note_block.chime 1 1.26 @4`, source when not master, range when set. */
    public fun toLines(): List<String> = steps.map { step ->
        buildString {
            append(step.sound.name().asString()).append(' ').append(step.sound.volume()).append(' ').append(step.sound.pitch())
            if (step.sound.source() != Sound.Source.MASTER) append(' ').append(Sound.Source.NAMES.key(step.sound.source()))
            if (step.tick > 0) append(" @").append(step.tick)
            step.range?.let { append(" ~").append(it) }
        }
    }
}

/** Builds a [SoundCue]; see [soundCue]. */
@SculkExperimental
@EffectDsl
public class SoundCueBuilder internal constructor() {
    private val steps = ArrayList<SoundStep>()
    private var last = 0

    /** Plays [sound] at [tick], heard [range] blocks away when set; see [SoundStep]. */
    public fun at(tick: Int, sound: Sound, range: Float? = null) {
        steps += SoundStep(tick, sound, range)
        last = maxOf(last, tick)
    }

    /** Plays the sound [key] at [tick], from [source], at [volume] and [pitch], heard [range] blocks away when set. */
    public fun at(
        tick: Int,
        key: Key,
        source: Sound.Source = Sound.Source.MASTER,
        volume: Float = 1f,
        pitch: Float = 1f,
        range: Float? = null,
    ) {
        at(tick, Sound.sound(key, source, volume, pitch), range)
    }

    /** Plays [sound] [ticks] after the latest sound added so far, heard [range] blocks away when set. */
    public fun after(ticks: Int, sound: Sound, range: Float? = null) {
        require(ticks >= 0) { "a sound follows zero ticks or more later, not $ticks" }
        at(last + ticks, sound, range)
    }

    /** Plays the sound [key] [ticks] after the latest sound added so far, heard [range] blocks away when set. */
    public fun after(
        ticks: Int,
        key: Key,
        source: Sound.Source = Sound.Source.MASTER,
        volume: Float = 1f,
        pitch: Float = 1f,
        range: Float? = null,
    ) {
        after(ticks, Sound.sound(key, source, volume, pitch), range)
    }

    internal fun build(): SoundCue = SoundCue.of(steps)
}

/** Declares a [SoundCue]. */
@SculkExperimental
public fun soundCue(build: SoundCueBuilder.() -> Unit): SoundCue = SoundCueBuilder().apply(build).build()
