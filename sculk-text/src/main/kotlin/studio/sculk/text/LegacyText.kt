package studio.sculk.text

import studio.sculk.annotation.SculkExperimental

/**
 * Turns text written with legacy formatting codes, as old configurations hold it, into a MiniMessage
 * template: `&a` and `§a` colours, `&l` and the other decorations, `&r` resets, `&#rrggbb` and the
 * `&x&r&r&g&g&b&b` form for hex colours. Everything else is text: `<` and `\` are escaped, so the
 * result never holds a tag the input did not spell as a code. [mixedToTemplate] instead keeps the
 * MiniMessage tags text already holds beside its codes.
 *
 * The result is a template, so this is for text an operator wrote in a configuration file, the same
 * trust a template has. Text a player typed never goes through here: it reaches a template as an
 * unparsed placeholder, where neither codes nor tags mean anything.
 *
 * ```kotlin
 * LegacyText.toTemplate("&2Cool &lSword") // <dark_green>Cool <bold>Sword</bold></dark_green>
 * LegacyText.mixedToTemplate("&cHello <bold>{player}", setOf("player")) // <red>Hello <bold><player></red>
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
    public fun toTemplate(legacy: String): String = convert(legacy, keepTags = false, placeholders = emptySet())

    /**
     * [legacy] as [toTemplate] converts it, with `{name}` and `%name%` turned into the `<name>` placeholder
     * for each name in [placeholders], exactly as spelled; any other braces and percent signs stay text.
     * Each name follows the placeholder naming rule (lower-case letters, digits, `_`, `-`); another
     * throws [IllegalArgumentException]. The values still enter only when the template is rendered.
     */
    public fun toTemplate(legacy: String, placeholders: Set<String>): String =
        convert(legacy, keepTags = false, placeholders = validNames(placeholders))

    /**
     * [text] that mixes legacy codes and MiniMessage tags, such as `&cHello <bold>world`, as a template:
     * codes outside tags convert as [toTemplate] converts them, and tags, their arguments included, are
     * kept exactly as written. A `<` begins a tag only when a tag name follows it, letters, digits, `_`,
     * `-`, after an optional `/` and then an optional `!`, `#` or `?`, and the name ends in `>` or in `:`
     * and arguments that reach a `>` on the same line, where a `<` or `>` inside `'` or `"` quotes is part of an argument. Any
     * other `<`, as in `a < b` or `<3`, is text and is escaped. `\<` and `\\` stay the escapes they are.
     * Codes and placeholders inside a tag's arguments are not converted.
     *
     * `{name}` and `%name%` become `<name>` for each name in [placeholders], as [toTemplate] with
     * placeholders does. A click whose whole URL is one of those placeholders, as in
     * `<click:open_url:'{url}'>vote</click>`, becomes `<url>vote</url>`, for a [TextAction] from
     * [TextActions.openUrl] to fill when the template is rendered; any other click is kept. A colour
     * code ends the decorations a code opened before it, as in a game client, and also closes tags
     * written after that code and still open.
     */
    public fun mixedToTemplate(text: String, placeholders: Set<String> = emptySet()): String =
        convert(text, keepTags = true, placeholders = validNames(placeholders))

    private fun validNames(names: Set<String>): Set<String> = names.onEach { TagNames.requireValid(it, "Placeholder name") }

    private fun convert(input: String, keepTags: Boolean, placeholders: Set<String>): String {
        val out = StringBuilder(input.length + 16)
        val open = ArrayList<String>()
        // For each <click> still open, the placeholder it became, or null when it is kept as written.
        val clicks = ArrayList<String?>()
        fun closeAll() {
            open.asReversed().forEach { out.append("</").append(it).append('>') }
            open.clear()
        }
        var index = 0
        while (index < input.length) {
            val char = input[index]
            if (keepTags && char == '\\' && index + 1 < input.length && (input[index + 1] == '<' || input[index + 1] == '\\')) {
                out.append(input, index, index + 2)
                index += 2
                continue
            }
            if (keepTags && char == '<') {
                val end = tagEnd(input, index)
                if (end > 0) {
                    val tag = input.substring(index, end)
                    when {
                        tag.startsWith("<click:", ignoreCase = true) -> {
                            val link = linkName(tag, placeholders)
                            clicks += link
                            if (link == null) out.append(tag) else out.append('<').append(link).append('>')
                        }

                        tag.equals("</click>", ignoreCase = true) && clicks.isNotEmpty() -> {
                            val link = clicks.removeAt(clicks.lastIndex)
                            if (link == null) out.append(tag) else out.append("</").append(link).append('>')
                        }

                        else -> out.append(tag)
                    }
                    index = end
                    continue
                }
            }
            if ((char == '{' || char == '%') && placeholders.isNotEmpty()) {
                val close = input.indexOf(if (char == '{') '}' else '%', index + 1)
                val name = if (close > index) input.substring(index + 1, close) else null
                if (name != null && name in placeholders) {
                    out.append('<').append(name).append('>')
                    index = close + 1
                    continue
                }
            }
            if ((char == '&' || char == '§') && index + 1 < input.length) {
                val code = input[index + 1].lowercaseChar()
                val hex = when {
                    code == '#' && index + 8 <= input.length && HEX.matches(
                        input.substring(index + 2, index + 8),
                    ) -> input.substring(index + 2, index + 8)

                    code == 'x' -> bungeeHex(input, index)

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

    /** The index just past the tag that starts at [start], or -1 when the `<` there does not begin one. */
    private fun tagEnd(text: String, start: Int): Int {
        var index = start + 1
        if (index < text.length && text[index] == '/') index++
        if (index < text.length && text[index] in TAG_PREFIXES) index++
        val nameStart = index
        while (index < text.length && isNameChar(text[index])) index++
        if (index == nameStart || index >= text.length) return -1
        if (text[index] == '>') return index + 1
        if (text[index] != ':') return -1
        var quote: Char? = null
        index++
        while (index < text.length) {
            val char = text[index]
            when {
                char == '\n' || char == '\r' -> return -1
                quote != null && char == '\\' -> index++
                quote != null && char == quote -> quote = null
                quote != null -> Unit
                char == '\'' || char == '"' -> quote = char
                char == '>' -> return index + 1
                char == '<' -> return -1
            }
            index++
        }
        return -1
    }

    /** The placeholder [tag] opens a link with, when it is `<click:open_url:'{name}'>` or `%name%` for a name in [placeholders]. */
    private fun linkName(tag: String, placeholders: Set<String>): String? {
        val match = LINK.matchEntire(tag) ?: return null
        val name = match.groups[2]?.value ?: match.groups[3]?.value
        return name?.takeIf { it in placeholders }
    }

    private val LINK = Regex("""<click:open_url:(['"]?)(?:\{([a-z0-9_-]+)}|%([a-z0-9_-]+)%)\1>""", RegexOption.IGNORE_CASE)

    private fun isNameChar(char: Char): Boolean = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '_' || char == '-'

    private const val TAG_PREFIXES = "!#?"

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
