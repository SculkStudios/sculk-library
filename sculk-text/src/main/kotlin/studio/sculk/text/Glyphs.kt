package studio.sculk.text

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.annotation.SculkExperimental

/**
 * A glyph of a resource pack's bitmap font: [character] drawn in [font] (`namespace:path`), [advance] pixels
 * wide, under the template name [name]. `sculk-resourcepack` builds these from a pack it built or bundled.
 */
@SculkExperimental
public class Glyph(public val name: String, public val font: String, public val character: String, public val advance: Int) {
    init {
        TagNames.requireValid(name, "Glyph")
        require(Key.parseable(font)) { "Glyph $name: '$font' is not a font key." }
        require(character.codePointCount(0, character.length) == 1) { "Glyph $name draws one character." }
        require(advance in -MAX_ADVANCE..MAX_ADVANCE) { "Glyph $name: an advance of $advance pixels is out of range." }
    }

    override fun equals(other: Any?): Boolean =
        other is Glyph && other.name == name && other.font == font && other.character == character && other.advance == advance

    override fun hashCode(): Int = listOf(name, font, character, advance).hashCode()

    override fun toString(): String = "Glyph($name, $font, U+%04X, $advance)".format(character.codePointAt(0))

    private companion object {
        const val MAX_ADVANCE = 4096
    }
}

/**
 * The glyphs and pixel shifts templates draw: `<glyph:coin>` inserts a pack glyph in its font, `<shift:-8>`
 * moves the cursor eight pixels back through the shift font, so GUI titles and HUD lines need no hand-written
 * private-use escapes. Install it with [Text.withGlyphs]; the tags are template tags, so a value rendered as a
 * placeholder can never draw a glyph or shift text.
 *
 * Neither tag throws: an unknown glyph, a malformed or out-of-range shift ([MAX_SHIFT] pixels either way) and
 * a shift without a shift font render [fallback] (`?` by default), visible so a typo is seen, not silent.
 * Glyphs and shifts are never bold, so their width is their advance; [widths] gives a [GlyphWidths] that
 * measures them exactly, for centring and alignment. Immutable and thread-safe.
 */
@SculkExperimental
public class Glyphs private constructor(
    private val glyphs: Map<String, Glyph>,
    /** The font `<shift:N>` draws in, `sculk:shift` by default, or null when the pack has none. */
    public val shiftFont: String?,
    /** What an unknown glyph or a bad shift renders. */
    public val fallback: Component,
) {
    /** The glyph names, sorted. */
    public val names: Set<String> get() = glyphs.keys

    /** The glyph named [name], or null. */
    public fun glyph(name: String): Glyph? = glyphs[name]

    /** These glyphs with [glyph] added; a name already taken, or its character in another font, throws [IllegalArgumentException]. */
    public fun with(glyph: Glyph): Glyphs = of(glyphs.values + glyph, shiftFont, fallback)

    /** These glyphs with every glyph of [other] added, under the same rules as [with]. */
    public fun with(other: Glyphs): Glyphs = of(glyphs.values + other.glyphs.values, shiftFont ?: other.shiftFont, fallback)

    /** These glyphs drawing [fallback] for unknown names and bad shifts. */
    public fun withFallback(fallback: Component): Glyphs = Glyphs(glyphs, shiftFont, fallback)

    /** The glyph [name] as a component, or [fallback] when there is none. */
    public fun component(name: String): Component {
        val glyph = glyphs[name] ?: return fallback
        return Component.text(glyph.character).font(Key.key(glyph.font)).decoration(TextDecoration.BOLD, false)
    }

    /** A shift of [pixels], negative to move back, or [fallback] beyond [MAX_SHIFT] or without a shift font. */
    public fun shift(pixels: Int): Component {
        val font = shiftFont ?: return fallback
        if (pixels !in -MAX_SHIFT..MAX_SHIFT) return fallback
        if (pixels == 0) return Component.empty()
        return Component.text(shiftText(pixels)).font(Key.key(font)).decoration(TextDecoration.BOLD, false)
    }

    /** The `<glyph:name>` and `<shift:N>` tags. */
    public fun resolver(): TagResolver = TagResolver.resolver(
        TagResolver.resolver(GLYPH_TAG) { arguments, _ ->
            val name = if (arguments.hasNext()) arguments.pop().value() else ""
            Tag.selfClosingInserting(component(name))
        },
        TagResolver.resolver(SHIFT_TAG) { arguments, _ ->
            val pixels = if (arguments.hasNext()) arguments.pop().value().trim().toIntOrNull() else null
            Tag.selfClosingInserting(pixels?.let(::shift) ?: fallback)
        },
    )

    /**
     * [base] with every glyph's and shift character's advance added, so `width`, `centre` and `wrap` measure
     * `<glyph>` and `<shift>` exactly. Characters are measured whatever font they are in, which is why
     * [with] refuses one character in two fonts.
     */
    public fun widths(base: GlyphWidths = GlyphWidths.DEFAULT): GlyphWidths {
        val advances = HashMap<Int, Int>()
        if (shiftFont != null) {
            for (power in 0 until SHIFT_POWERS) {
                advances[FIRST_BACKWARD + power] = -(1 shl power)
                advances[FIRST_FORWARD + power] = 1 shl power
            }
        }
        glyphs.values.forEach { advances[it.character.codePointAt(0)] = it.advance }
        return base.withAdvances(advances)
    }

    override fun toString(): String = "Glyphs(${glyphs.size} glyphs, shift font $shiftFont)"

    @SculkExperimental
    public companion object {
        /** The shift font `sculk-resourcepack-model`'s `ShiftFont` writes. */
        public const val SHIFT_FONT: String = "sculk:shift"

        /** The largest shift either way, in pixels: the shift font has powers of two up to 1024. */
        public const val MAX_SHIFT: Int = 2047

        // The layout ShiftFont writes: U+F801 + i moves back 2^i pixels, U+F821 + i forward, i from 0 to 10.
        private const val FIRST_BACKWARD = 0xF801
        private const val FIRST_FORWARD = 0xF821
        private const val SHIFT_POWERS = 11
        private const val GLYPH_TAG = "glyph"
        private const val SHIFT_TAG = "shift"

        /** No glyphs, shifting through [SHIFT_FONT]. */
        public val EMPTY: Glyphs = Glyphs(emptyMap(), SHIFT_FONT, Component.text("?"))

        /**
         * [glyphs] shifting through [shiftFont]. Two glyphs with one name, or one character drawn in two fonts,
         * throw [IllegalArgumentException]; the same glyph twice is kept once.
         */
        public fun of(glyphs: Collection<Glyph>, shiftFont: String? = SHIFT_FONT, fallback: Component = EMPTY.fallback): Glyphs {
            require(shiftFont == null || Key.parseable(shiftFont)) { "'$shiftFont' is not a font key." }
            val byName = sortedMapOf<String, Glyph>()
            val byCharacter = HashMap<Int, Glyph>()
            glyphs.forEach { glyph ->
                val named = byName[glyph.name]
                require(named == null || named == glyph) { "Glyph ${glyph.name} is defined twice: $named and $glyph." }
                val codePoint = glyph.character.codePointAt(0)
                val drawn = byCharacter[codePoint]
                require(drawn == null || drawn == glyph || (drawn.font == glyph.font && drawn.advance == glyph.advance)) {
                    "Glyphs ${drawn?.name} and ${glyph.name} draw U+%04X differently.".format(codePoint)
                }
                byName[glyph.name] = glyph
                byCharacter[codePoint] = glyph
            }
            return Glyphs(byName, shiftFont, fallback)
        }

        // A shift as the powers of two its magnitude is made of, smallest first.
        private fun shiftText(pixels: Int): String {
            val magnitude = kotlin.math.abs(pixels)
            val first = if (pixels < 0) FIRST_BACKWARD else FIRST_FORWARD
            return buildString {
                for (power in 0 until SHIFT_POWERS) {
                    if (magnitude and (1 shl power) != 0) appendCodePoint(first + power)
                }
            }
        }
    }
}
