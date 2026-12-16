package studio.sculk.doctor

import studio.sculk.Secret

/**
 * Masks by key in text no YAML reader accepts, line by line. Where a value ends is a guess here, so every doubt hides
 * more: a line that names a secret is always seen, also inside what looks like a quoted value, and only a line that
 * can start another setting ends a secret.
 */
internal class YamlLines(private val keys: SecretKeys) {
    fun mask(text: String): String {
        val lines = text.lines()
        val out = ArrayList<String>(lines.size)
        val parents = ArrayList<Pair<Int, KeyPath>>()
        var masked = false
        // Lines indented deeper than this belong to a secret.
        var secretAt = NONE
        var secretList = false
        // Quotes in a `|` or `>` block are text and open nothing.
        var secretBlock = false
        // The last line of a quoted value or a bracket that holds a secret.
        var hiddenTo = NONE
        // Where the dashes of the lists around the current line stand.
        val dashes = ArrayList<Int>()
        lines.forEachIndexed { n, line ->
            val indent = line.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) Int.MAX_VALUE else it }
            val comment = indent < line.length && line[indent] == '#'
            val match = if (comment) null else KEY_LINE.matchEntire(line)
            val item = !comment && ITEM.containsMatchIn(line)
            val knownItem = item && indent in dashes
            if (secretAt == NONE && !comment && indent != Int.MAX_VALUE) {
                while (dashes.isNotEmpty() && (dashes.last() > indent || (!item && dashes.last() == indent))) dashes.removeLast()
                if (item && dashes.lastOrNull() != indent) dashes += indent
            }
            val value = match?.groupValues?.get(3) ?: ITEM.find(line)?.let { line.substring(it.value.length) } ?: line
            val keyAt = match?.groupValues?.get(1)?.length ?: indent
            val path = match?.let { found ->
                KeyPath(unquote(found.groupValues[2]), parents.lastOrNull { it.first < keyAt }?.second)
            }
            if (path != null && keys.matches(path)) {
                if (n > hiddenTo && (secretAt == NONE || keyAt <= secretAt)) {
                    out += line.substring(0, keyAt) + match.groupValues[2] + ": " + Secret.REDACTED
                }
                if (secretAt == NONE || keyAt <= secretAt) {
                    secretAt = keyAt
                    secretList = opens(value)
                    secretBlock = BLOCK.matches(bare(value))
                }
                masked = true
                hiddenTo = maxOf(hiddenTo, closing(lines, n, value))
                return@forEachIndexed
            }
            if (secretAt != NONE || n <= hiddenTo) {
                val inList = secretList && indent == secretAt && ITEM.containsMatchIn(line)
                val ends = indent <= secretAt && !inList && (if (item) knownItem else path != null || DOCUMENT.matches(line))
                if (n <= hiddenTo || !ends) {
                    if (!comment && !secretBlock && indent != Int.MAX_VALUE) hiddenTo = maxOf(hiddenTo, closing(lines, n, value))
                    return@forEachIndexed
                }
                secretAt = NONE
            }
            if (indent == Int.MAX_VALUE || comment) {
                out += line
                return@forEachIndexed
            }
            while (parents.isNotEmpty() && parents.last().first >= keyAt) parents.removeLast()
            val bracket = line.indexOfAny(BRACKETS)
            if (bracket >= 0) {
                val end = maxOf(n, closing(lines, n, value))
                val held = lines.subList(n, end + 1).joinToString("\n").substring(bracket)
                if (flowHolds(held, path ?: parents.lastOrNull()?.second)) {
                    out += line.substring(0, bracket) + Secret.REDACTED
                    masked = true
                    secretAt = keyAt
                    secretList = false
                    secretBlock = false
                    hiddenTo = end
                    return@forEachIndexed
                }
            }
            // `token:x`, `host: a token: x` and `"token: x` are typing errors, so a secret name counts wherever it stands.
            val named = INLINE.findAll(line).firstOrNull { keys.matches(KeyPath(it.groupValues[1], null)) }
            if (named != null) {
                val rest = line.substring(named.range.last + 1)
                out += line.substring(0, named.range.first) + named.value.trimEnd() + " " + Secret.REDACTED
                masked = true
                secretAt = keyAt
                secretList = opens(rest)
                secretBlock = BLOCK.matches(bare(rest))
                hiddenTo = maxOf(hiddenTo, closing(lines, n, rest))
                return@forEachIndexed
            }
            out += line
            if (path != null && opens(value)) parents += keyAt to path
        }
        if (!masked) return text
        // A secret at the end also hides the empty string after the last line break.
        if (text.endsWith("\n") && out.lastOrNull() != "") out += ""
        return out.joinToString("\n")
    }

    /** Whether a key inside the `{ … }` or `[ … ]` that [text] starts with names a secret. */
    fun flowHolds(text: String, under: KeyPath?): Boolean =
        FLOW_KEY.findAll(text).any { keys.matchesWithin(under, unquote(it.groupValues[1])) }

    private fun opens(value: String) = bare(value).let { it.isEmpty() || it.startsWith("#") }

    /** The line on which the quote or bracket that [value] on line [n] starts with is closed, or -1 when none is. */
    private fun closing(lines: List<String>, n: Int, value: String): Int {
        val first = bare(value)
        if (first.isEmpty() || first[0] !in OPENING) return NONE
        var quote: Char? = null
        var depth = 0
        var before = ':'
        val quoted = first[0] == '"' || first[0] == '\''
        for (at in n until minOf(lines.size, n + if (quoted) QUOTE_LINES else BRACKET_LINES)) {
            val line = if (at == n) first else lines[at]
            var i = 0
            while (i < line.length) {
                val char = line[i]
                when {
                    quote == '"' && char == '\\' -> i++

                    quote == '\'' && char == '\'' && line.getOrNull(i + 1) == '\'' -> i++

                    quote != null -> if (char == quote) {
                        if (depth == 0) return at
                        quote = null
                        before = char
                    }

                    (char == '"' || char == '\'') && before in ":,{[" -> quote = char

                    char == '#' && (i == 0 || line[i - 1].isWhitespace()) -> i = line.length

                    else -> {
                        if (char == '{' || char == '[') depth++
                        if ((char == '}' || char == ']') && --depth == 0) return at
                        if (!char.isWhitespace()) before = char
                    }
                }
                i++
            }
        }
        return NONE
    }

    companion object {
        private const val NONE = -1

        // How far a closing quote or bracket is searched for, which bounds the work on a file full of unclosed ones.
        private const val QUOTE_LINES = 1000
        private const val BRACKET_LINES = 200
        private const val OPENING = "\"'{["
        private val BRACKETS = charArrayOf('{', '[')

        /** A key as written: double quoted, single quoted, or plain, where a `:` or `#` can be part of it. */
        private const val KEY = """"(?:\\.|[^"\\])*+"|'(?:''|[^'])*+'|[^\s#'"{\[](?:[^:#]|:(?!\s|$)|(?<!\s)#)*+"""
        val KEY_LINE: Regex = Regex("""^(\h*+(?:-\h++)*+)($KEY)\h*+:(?:\h++([\s\S]*))?$""")
        private val FLOW_KEY = Regex(
            """[{\[,]\s*+("(?:\\.|[^"\\])*+"|'(?:''|[^'])*+'|[^\s#'":{}\[\],](?:[^:{}\[\],]|:(?![\s,\]}]|$))*+)\s*+:""",
        )
        private val INLINE = Regex("""(?<![\w.$-])([\w.$-]++)["']?\h*+[:=]["']?\h*+""")
        private val BLOCK = Regex("""^[|>][+\-\d]*\s*(?:#.*)?$""")
        private val ITEM = Regex("""^\h*+(?:-(?:\h++|$))++""")
        private val DOCUMENT = Regex("""^(?:---|\.\.\.)(?:\s.*)?$""")
        private val PROPERTIES = Regex("""^(?:[&!]\S*+(?:\h++|$))++""")

        /** [value] without an anchor or a tag in front. */
        private fun bare(value: String) = value.trimStart().replaceFirst(PROPERTIES, "")

        fun unquote(key: String): String {
            val name = bare(key).trim()
            return when {
                name.length < 2 -> name
                name.startsWith('\'') && name.endsWith('\'') -> name.substring(1, name.length - 1).replace("''", "'")
                name.startsWith('"') && name.endsWith('"') -> name.substring(1, name.length - 1).replace(Regex("""\\(.)"""), "$1")
                else -> name
            }
        }
    }
}
