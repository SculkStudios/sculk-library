package studio.sculk.effect

import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Color
import org.bukkit.FireworkEffect
import org.bukkit.inventory.meta.FireworkMeta
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * One explosion of a firework: its [shape], the [colors] its sparks start in, the [fadeColors] they
 * fade to, and whether they [flicker] and leave a [trail]. Immutable; making one needs no server.
 */
@SculkExperimental
public class FireworkBurst(
    public val shape: FireworkEffect.Type,
    colors: List<Color>,
    fadeColors: List<Color> = emptyList(),
    public val flicker: Boolean = false,
    public val trail: Boolean = false,
) {
    public val colors: List<Color> = colors.toList()
    public val fadeColors: List<Color> = fadeColors.toList()

    init {
        require(this.colors.isNotEmpty()) { "a firework burst has at least one colour" }
    }

    /** This burst as Bukkit's [FireworkEffect]. */
    public fun toEffect(): FireworkEffect =
        FireworkEffect.builder().with(shape).withColor(colors).withFade(fadeColors).flicker(flicker).trail(trail).build()

    override fun equals(other: Any?): Boolean = other is FireworkBurst && other.identity() == identity()

    override fun hashCode(): Int = identity().hashCode()

    private fun identity(): List<Any> = listOf(shape, colors, fadeColors, flicker, trail)

    override fun toString(): String = "FireworkBurst($shape, $colors, fade=$fadeColors, flicker=$flicker, trail=$trail)"
}

/**
 * A firework: the [bursts] it explodes into and the [power] it flies with, 0 to 127, each level about
 * half a second of flight, as a rocket's flight duration. Launch one with `Effects.launch`, or burst
 * one in place with `Effects.burst`. Immutable; making or parsing one needs no server.
 *
 * ```kotlin
 * val gold = FireworkSpec.of(FireworkEffect.Type.STAR, Color.ORANGE, Color.YELLOW)
 * val show = FireworkSpec.parse("ball_large #ff5555,#ffaa00 fade=white trail flicker; star gold power=2")
 * ```
 */
@SculkExperimental
public class FireworkSpec(bursts: List<FireworkBurst>, public val power: Int = 1) {
    public val bursts: List<FireworkBurst> = bursts.toList()

    init {
        require(this.bursts.isNotEmpty()) { "a firework has at least one burst" }
        require(power in 0..MAX_POWER) { "a firework's power is 0 to $MAX_POWER, not $power" }
    }

    /** This firework with another [power]. */
    public fun withPower(power: Int): FireworkSpec = FireworkSpec(bursts, power)

    /** Writes the bursts and the power into [meta], replacing what it held, and returns it. */
    public fun applyTo(meta: FireworkMeta): FireworkMeta {
        meta.clearEffects()
        meta.addEffects(bursts.map(FireworkBurst::toEffect))
        meta.power = power
        return meta
    }

    override fun equals(other: Any?): Boolean = other is FireworkSpec && other.bursts == bursts && other.power == power

    override fun hashCode(): Int = 31 * bursts.hashCode() + power

    override fun toString(): String = "FireworkSpec($bursts, power=$power)"

    @SculkExperimental
    public companion object {
        /** The highest power Minecraft gives a firework. */
        public const val MAX_POWER: Int = 127

        /** One burst of [shape] in [colors], with power 1. */
        public fun of(shape: FireworkEffect.Type, vararg colors: Color): FireworkSpec =
            FireworkSpec(listOf(FireworkBurst(shape, colors.toList())))

        /**
         * The firework [text] describes, as configuration writes it: bursts separated by `;`, each a
         * shape, its colours separated by commas, then optionally `fade=` with colours, `flicker` and
         * `trail`; and anywhere, `power=` from 0 to 127, 1 when left out.
         *
         * `ball red` · `ball_large #ff5555,#ffaa00 fade=white trail flicker` · `star gold; creeper green power=2`
         *
         * Shapes are `ball`, `ball_large`, `star`, `burst` and `creeper`, or Minecraft's own names
         * `small_ball` and `large_ball`. Colours are `#rrggbb` or a text colour name such as `gold`
         * or `dark_purple`. An [SculkFailure.InvalidInput] names what was wrong.
         */
        public fun parse(text: String): SculkResult<FireworkSpec> {
            var power = 1
            val bursts = ArrayList<FireworkBurst>()
            for (segment in text.split(';')) {
                val tokens = segment.trim().split(' ', '\t').filter { it.isNotEmpty() }
                val (options, words) = tokens.partition { it.startsWith("power=", ignoreCase = true) }
                for (option in options) {
                    power = option.substringAfter('=').toIntOrNull()?.takeIf { it in 0..MAX_POWER }
                        ?: return invalid(text, "power= with a whole number from 0 to $MAX_POWER", "'$option'")
                }
                if (words.isEmpty()) {
                    if (options.isEmpty()) return invalid(text, "a shape such as ball, then its colours", "nothing")
                    continue
                }
                when (val burst = burst(words, text)) {
                    is SculkResult.Success -> bursts += burst.value
                    is SculkFailure -> return burst
                }
            }
            if (bursts.isEmpty()) return invalid(text, "a shape such as ball, then its colours", "only a power")
            return SculkResult.success(FireworkSpec(bursts, power))
        }

        private fun burst(words: List<String>, text: String): SculkResult<FireworkBurst> {
            val shape = SHAPES[words[0].lowercase()]
                ?: return invalid(text, "a shape: ${SHAPES.keys.joinToString()}", "'${words[0]}'")
            val colors = words.getOrNull(1)?.takeIf { '=' !in it && it.lowercase() !in FLAGS }
                ?: return invalid(text, "colours after ${words[0]}, such as red or #ff0000", "nothing")
            val starting = colors(colors) ?: return invalid(text, "colours such as red,#ffaa00", "'$colors'")
            var fade = emptyList<Color>()
            var flicker = false
            var trail = false
            for (word in words.drop(2)) {
                when {
                    word.equals("flicker", ignoreCase = true) -> flicker = true

                    word.equals("trail", ignoreCase = true) -> trail = true

                    word.startsWith("fade=", ignoreCase = true) -> fade = colors(word.substringAfter('='))
                        ?: return invalid(text, "fade= with colours such as white,#aaaaaa", "'$word'")

                    else -> return invalid(text, "fade=, flicker, trail or power=", "'$word'")
                }
            }
            return SculkResult.success(FireworkBurst(shape, starting, fade, flicker, trail))
        }

        private fun colors(text: String): List<Color>? {
            val parts = text.split(',').map { it.trim() }
            if (parts.any { it.isEmpty() }) return null
            return parts.map { color(it) ?: return null }
        }

        private fun color(text: String): Color? {
            if (text.startsWith("#")) {
                return text.drop(1).takeIf { it.length == 6 }?.toIntOrNull(16)?.let(Color::fromRGB)
            }
            return NamedTextColor.NAMES.value(text.lowercase())?.let { Color.fromRGB(it.value()) }
        }

        private val SHAPES: Map<String, FireworkEffect.Type> = linkedMapOf(
            "ball" to FireworkEffect.Type.BALL,
            "ball_large" to FireworkEffect.Type.BALL_LARGE,
            "star" to FireworkEffect.Type.STAR,
            "burst" to FireworkEffect.Type.BURST,
            "creeper" to FireworkEffect.Type.CREEPER,
            "small_ball" to FireworkEffect.Type.BALL,
            "large_ball" to FireworkEffect.Type.BALL_LARGE,
        )

        private val FLAGS = setOf("flicker", "trail")

        private fun invalid(text: String, expected: String, received: String): SculkFailure =
            SculkFailure.InvalidInput("firework '${text.trim()}'", expected, received)
    }
}
