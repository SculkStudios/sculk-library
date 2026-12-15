package studio.sculk.text

import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable

/**
 * Named, semantic styles a template uses instead of colours: `<primary>`, `<danger>`, `<muted>`.
 * Changing a theme restyles every message without touching a template.
 *
 * Styles are expanded into MiniMessage tags in the template before it is parsed. Only templates
 * are expanded, never values, so a value can never pull in a style or any other markup.
 */
@SculkStable
public class Theme private constructor(private val styles: Map<String, ThemeStyle>) {
    /** The names of every style, as a template writes them between angle brackets. */
    public val names: Set<String> get() = styles.keys

    /** The style named [name], or null when the theme has none. */
    public operator fun get(name: String): ThemeStyle? = styles[name]

    /**
     * The names among [names] that are also styles of this theme, in the order given. A placeholder
     * with such a name fills `<name>` for its render instead of the style, so a template that uses
     * the style loses it; assert this is empty for every placeholder name a plugin passes.
     */
    @SculkExperimental
    public fun collisions(names: Collection<String>): Set<String> = names.filterTo(LinkedHashSet()) { it in styles }

    /** A copy with [name] set to [style]. */
    public fun with(name: String, style: ThemeStyle): Theme = Theme(styles + (validName(name) to style))

    /**
     * [template] with every `<name>` and `</name>` of a style replaced by the tags that render it,
     * except the styles in [hidden], which are left as written for a placeholder of the same name.
     */
    internal fun expand(template: String, hidden: Set<String> = emptySet()): String {
        if ('<' !in template) return template
        return TAG.replace(template) { match ->
            val (slash, name) = match.destructured
            val style = styles[name]?.takeIf { name !in hidden } ?: return@replace match.value
            if (slash.isEmpty()) style.open else style.close
        }
    }

    /** The styles among [names] that [template] opens or closes as a tag. */
    internal fun used(template: String, names: Set<String>): Set<String> {
        if ('<' !in template) return emptySet()
        return TAG.findAll(template).mapNotNullTo(LinkedHashSet()) { match -> match.groupValues[2].takeIf { it in names } }
    }

    /** The names of the styles [template] opens or closes, each once: the only ones [expand] would replace there. */
    internal fun namesIn(template: String): Array<String> {
        if ('<' !in template) return emptyArray()
        return TAG.findAll(template).map { it.groupValues[2] }.filter { it in styles }.distinct().toList().toTypedArray()
    }

    @SculkStable
    public companion object {
        private val TAG = Regex("<(/?)(${TagNames.PATTERN})>")

        /** A theme with no styles, so every tag in a template is left for MiniMessage. */
        public val EMPTY: Theme = Theme(emptyMap())

        /** A neutral starting point; every plugin is expected to choose its own colours. */
        public val DEFAULT: Theme = of(
            "primary" to ThemeStyle.Solid("#8B7CF6"),
            "secondary" to ThemeStyle.Solid("#5EC4D6"),
            "value" to ThemeStyle.Solid("#F5F5F5"),
            "muted" to ThemeStyle.Solid("#9AA0A6"),
            "success" to ThemeStyle.Solid("#5BD08A"),
            "warning" to ThemeStyle.Solid("#F2C14E"),
            "danger" to ThemeStyle.Solid("#F2545B"),
        )

        /**
         * A theme of [styles]; a later pair replaces an earlier one with the same name. Throws
         * [IllegalArgumentException] for a malformed name or one that would hide a MiniMessage tag.
         */
        public fun of(vararg styles: Pair<String, ThemeStyle>): Theme = Theme(
            styles.associate { (name, style) ->
                validName(name) to style
            },
        )

        private fun validName(name: String): String {
            TagNames.requireValid(name, "Theme style")
            require(!TagResolver.standard().has(name)) { "Theme style '$name' would hide MiniMessage's own <$name> tag." }
            return name
        }
    }
}

/** How one theme style renders. */
@SculkStable
public sealed interface ThemeStyle {
    /** The MiniMessage tags that open the style. */
    public val open: String

    /** The MiniMessage tags that close it, in reverse order. */
    public val close: String

    /** One colour, optionally with decorations such as `bold` or `italic`. Keeps a copy of [decorations]. */
    @SculkStable
    public class Solid(
        /** The colour as `#rrggbb`. */
        public val hex: String,
        decorations: List<String> = emptyList(),
    ) : ThemeStyle {
        /** MiniMessage decoration names, opened in this order and closed in reverse. */
        public val decorations: List<String> = decorations.toList()

        init {
            require(HEX.matches(hex)) { "'$hex' is not a #rrggbb colour." }
            this.decorations.forEach { require(it in DECORATIONS) { "'$it' is not a text decoration; use one of $DECORATIONS." } }
        }

        override val open: String = "<$hex>" + this.decorations.joinToString("") { "<$it>" }

        override val close: String = this.decorations.asReversed().joinToString("") { "</$it>" } + "</$hex>"

        override fun equals(other: Any?): Boolean = other is Solid && other.hex == hex && other.decorations == decorations

        override fun hashCode(): Int = 31 * hex.hashCode() + decorations.hashCode()

        override fun toString(): String = "Solid(hex=$hex, decorations=$decorations)"
    }

    /** A gradient across two or more colours. Keeps a copy of [colours]. */
    @SculkStable
    public class Gradient(colours: List<String>) : ThemeStyle {
        /** The colours as `#rrggbb`, from the start of the styled text to its end. */
        public val colours: List<String> = colours.toList()

        init {
            require(this.colours.size >= 2) { "A gradient needs at least two colours, but has ${this.colours.size}." }
            this.colours.forEach { require(HEX.matches(it)) { "'$it' is not a #rrggbb colour." } }
        }

        override val open: String = "<gradient:${this.colours.joinToString(":")}>"

        override val close: String = "</gradient>"

        override fun equals(other: Any?): Boolean = other is Gradient && other.colours == colours

        override fun hashCode(): Int = colours.hashCode()

        override fun toString(): String = "Gradient(colours=$colours)"
    }

    private companion object {
        val HEX = Regex("#[0-9a-fA-F]{6}")
        val DECORATIONS = setOf("bold", "italic", "underlined", "strikethrough", "obfuscated")
    }
}
