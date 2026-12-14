package studio.sculk.votifier

/**
 * The JSON of Votifier v2 messages: objects of strings, numbers, booleans and nulls, read strictly
 * from hostile input. Nesting is bounded and a duplicate key is refused, so two readers can never
 * disagree on what a signed payload said.
 */
internal object VotifierJson {
    /** A number as it was written; a timestamp keeps its exact digits. */
    class Number(val text: String)

    class Malformed(message: String) : Exception(message, null, false, false)

    private const val MAX_DEPTH = 8

    /** Parses [text] as one JSON object, or throws [Malformed]. */
    fun parseObject(text: String): Map<String, Any?> {
        val reader = Reader(text)
        reader.skipSpace()
        val value = reader.objectValue(0)
        reader.skipSpace()
        if (!reader.atEnd) throw Malformed("text after the object")
        return value
    }

    /** One JSON object of string members, in order. */
    fun write(vararg members: Pair<String, String>): String =
        members.joinToString(",", "{", "}") { (key, value) -> "${quote(key)}:${quote(value)}" }

    fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
            }
        }
        append('"')
    }

    private class Reader(private val text: String) {
        private var at = 0

        val atEnd: Boolean get() = at >= text.length

        fun skipSpace() {
            while (at < text.length && text[at] in " \t\r\n") at++
        }

        fun objectValue(depth: Int): Map<String, Any?> {
            if (depth >= MAX_DEPTH) throw Malformed("nesting deeper than $MAX_DEPTH")
            expect('{')
            val members = LinkedHashMap<String, Any?>()
            skipSpace()
            if (peek() == '}') {
                at++
                return members
            }
            while (true) {
                skipSpace()
                val key = string()
                skipSpace()
                expect(':')
                skipSpace()
                if (members.containsKey(key)) throw Malformed("a duplicate key")
                members[key] = value(depth)
                skipSpace()
                when (next()) {
                    ',' -> continue
                    '}' -> return members
                    else -> throw Malformed("a member not followed by ',' or '}'")
                }
            }
        }

        private fun arrayValue(depth: Int): List<Any?> {
            if (depth >= MAX_DEPTH) throw Malformed("nesting deeper than $MAX_DEPTH")
            expect('[')
            val items = ArrayList<Any?>()
            skipSpace()
            if (peek() == ']') {
                at++
                return items
            }
            while (true) {
                skipSpace()
                items += value(depth)
                skipSpace()
                when (next()) {
                    ',' -> continue
                    ']' -> return items
                    else -> throw Malformed("an item not followed by ',' or ']'")
                }
            }
        }

        private fun value(depth: Int): Any? = when (peek()) {
            '{' -> objectValue(depth + 1)
            '[' -> arrayValue(depth + 1)
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> number()
        }

        private fun literal(word: String, value: Any?): Any? {
            if (!text.startsWith(word, at)) throw Malformed("an unknown literal")
            at += word.length
            return value
        }

        private fun number(): Number {
            val start = at
            if (peek() == '-') at++
            if (peek() == '0') {
                at++
            } else {
                digits()
            }
            if (peek() == '.') {
                at++
                digits()
            }
            if (peek() == 'e' || peek() == 'E') {
                at++
                if (peek() == '+' || peek() == '-') at++
                digits()
            }
            return Number(text.substring(start, at))
        }

        private fun digits() {
            val start = at
            while (at < text.length && text[at] in '0'..'9') at++
            if (at == start) throw Malformed("a number without digits")
        }

        fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                val char = next()
                when {
                    char == '"' -> return out.toString()
                    char == '\\' -> out.append(escape())
                    char < ' ' -> throw Malformed("a control character in a string")
                    else -> out.append(char)
                }
            }
        }

        private fun escape(): Char = when (val char = next()) {
            '"', '\\', '/' -> char

            'b' -> '\b'

            'f' -> '\u000C'

            'n' -> '\n'

            'r' -> '\r'

            't' -> '\t'

            'u' -> {
                if (at + 4 > text.length) throw Malformed("a short \\u escape")
                val code = text.substring(at, at + 4).toIntOrNull(16) ?: throw Malformed("a bad \\u escape")
                at += 4
                code.toChar()
            }

            else -> throw Malformed("an unknown escape")
        }

        private fun expect(char: Char) {
            if (next() != char) throw Malformed("'$char' expected")
        }

        private fun peek(): Char = if (at < text.length) text[at] else END

        private fun next(): Char {
            if (at >= text.length) throw Malformed("the text ended early")
            return text[at++]
        }

        private companion object {
            const val END = '\u0000'
        }
    }
}
