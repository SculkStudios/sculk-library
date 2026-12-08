package studio.sculk.text

import studio.sculk.annotation.SculkExperimental

/**
 * Turns text written with legacy formatting codes, as old configurations hold it, into a MiniMessage
 * template: `&a` and `§a` colours, `&l` and the other decorations, `&r` resets, `&#rrggbb` and the
 * `&x&r&r&g&g&b&b` form for hex colours. Everything else is text: `<` and `\` are escaped, so the
 * result never holds a tag the input did not spell as a code.
 *
 * The result is a template, so this is for text an operator wrote in a configuration file, the same
 * trust a template has. Text a player typed never goes through here: it reaches a template as an
 * unparsed placeholder, where neither codes nor tags mean anything.
 *
 * ```kotlin
 * LegacyText.toTemplate("&2Cool &lSword") // <dark_green>Cool <bold>Sword</bold></dark_green>
 * ```
 */
@SculkExperimental
public object LegacyText {
    private val COLORS = mapOf(
        '0' to "black", '1' to "dark_blue", '2' to "dark_green", '3' to "dark_aqua",
        '4' to "dark_red", '5' to "dark_purple", '6' to "gold", '7' to "gray",
        '8' to "dark_gray", '9' to "blue", 'a' to "green", 'b' to "aqua",
        'c' to "red", 'd' to "light_purple", 'e' to "yellow", 'f' to "white",
    )
    private val DECORATIONS = mapOf('k' to "obfuscated", 'l' to "bold", 'm' to "strikethrough", 'n' to "underlined", 'o' to "italic")
    private val HEX = Regex("[0-9a-fA-F]{6}")
    private val CODE = Regex("[&§](?:[0-9a-fk-orA-FK-OR]|#[0-9a-fA-F]{6}|x(?:[&§][0-9a-fA-F]){6})", RegexOption.IGNORE_CASE)

    /** Whether [text] holds any legacy code this object converts. */
    public fun isLegacy(text: String): Boolean = CODE.containsMatchIn(text)

    /** [legacy] as a MiniMessage template; see the class description for what converts and what is escaped. */
    public fun toTemplate(legacy: String): String {
        val out = StringBuilder(legacy.length + 16)
        val open = ArrayList<String>()
        fun closeAll() {
            open.asReversed().forEach { out.append("</").append(it).append('>') }
            open.clear()
        }
        var index = 0
        while (index < legacy.length) {
            val char = legacy[index]
            if ((char == '&' || char == '§') && index + 1 < legacy.length) {
                val code = legacy[index + 1].lowercaseChar()
                val hex = when {
                    code == '#' && index + 8 <= legacy.length && HEX.matches(
                        legacy.substring(index + 2, index + 8),
                    ) -> legacy.substring(index + 2, index + 8)

                    code == 'x' -> bungeeHex(legacy, index)

                    else -> null
                }
                val color = hex?.let { "#${it.lowercase()}" } ?: COLORS[code]
                val decoration = DECORATIONS[code]
                when {
                    color != null -> {
                        closeAll()
                        out.append('<').append(color).append('>')
                        open += color
                        index += when {
                            hex == null -> 2
                            code == '#' -> 8
                            else -> 14
                        }
                        continue
                    }

                    decoration != null -> {
                        if (decoration !in open) {
                            out.append('<').append(decoration).append('>')
                            open += decoration
                        }
                        index += 2
                        continue
                    }

                    code == 'r' -> {
                        closeAll()
                        index += 2
                        continue
                    }
                }
            }
            if (char == '<' || char == '\\') out.append('\\')
            out.append(char)
            index++
        }
        closeAll()
        return out.toString()
    }

    // &x&r&r&g&g&b&b: six digits, each behind its own marker.
    private fun bungeeHex(text: String, start: Int): String? {
        if (start + 14 > text.length) return null
        val digits = StringBuilder(6)
        for (digit in 0 until 6) {
            val marker = text[start + 2 + digit * 2]
            val value = text[start + 3 + digit * 2]
            if ((marker != '&' && marker != '§') || value.digitToIntOrNull(16) == null) return null
            digits.append(value)
        }
        return digits.toString()
    }
}
