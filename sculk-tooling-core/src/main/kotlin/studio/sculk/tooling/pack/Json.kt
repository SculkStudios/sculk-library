package studio.sculk.tooling.pack

/** A parsed JSON value: [Map], [List], [String], [Double] or [Long] numbers, [Boolean], or [JsonNull]. */
internal object JsonNull

/** A JSON document that is not well-formed, with the 1-based line and column of the first problem. */
internal class JsonSyntaxError(val line: Int, val column: Int, val problem: String) : Exception("line $line, column $column: $problem")

/**
 * A strict RFC 8259 reader. Minecraft reads pack JSON leniently, but comments, single quotes and trailing
 * commas are mistakes in a pack someone else may load, so the build refuses them.
 */
internal class JsonReader private constructor(private val text: String) {
    private var at = 0

    private fun fail(problem: String): Nothing {
        val before = text.substring(0, at.coerceAtMost(text.length))
        throw JsonSyntaxError(before.count { it == '\n' } + 1, at - before.lastIndexOf('\n'), problem)
    }

    private fun skipWhitespace() {
        while (at < text.length && text[at] in " \t\r\n") at++
    }

    private fun peek(): Char = if (at < text.length) text[at] else fail("unexpected end of input")

    private fun expect(char: Char) {
        if (peek() != char) fail("expected '$char', found '${peek()}'")
        at++
    }

    private fun value(depth: Int): Any {
        if (depth > MAX_DEPTH) fail("nested deeper than $MAX_DEPTH")
        skipWhitespace()
        return when (peek()) {
            '{' -> obj(depth)
            '[' -> array(depth)
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", JsonNull)
            else -> number()
        }
    }

    private fun literal(word: String, result: Any): Any {
        if (!text.startsWith(word, at)) fail("unexpected '${peek()}'")
        at += word.length
        return result
    }

    private fun obj(depth: Int): Map<String, Any> {
        expect('{')
        val result = LinkedHashMap<String, Any>()
        skipWhitespace()
        if (peek() == '}') {
            at++
            return result
        }
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail("expected a quoted key, found '${peek()}'")
            val key = string()
            skipWhitespace()
            expect(':')
            result[key] = value(depth + 1)
            skipWhitespace()
            when (peek()) {
                ',' -> at++

                '}' -> {
                    at++
                    return result
                }

                else -> fail("expected ',' or '}', found '${peek()}'")
            }
        }
    }

    private fun array(depth: Int): List<Any> {
        expect('[')
        val result = ArrayList<Any>()
        skipWhitespace()
        if (peek() == ']') {
            at++
            return result
        }
        while (true) {
            result.add(value(depth + 1))
            skipWhitespace()
            when (peek()) {
                ',' -> at++

                ']' -> {
                    at++
                    return result
                }

                else -> fail("expected ',' or ']', found '${peek()}'")
            }
        }
    }

    private fun string(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            val char = peek()
            at++
            when {
                char == '"' -> return out.toString()

                char == '\\' -> {
                    val escape = peek()
                    at++
                    when (escape) {
                        '"', '\\', '/' -> out.append(escape)

                        'b' -> out.append('\b')

                        'f' -> out.append('\u000c')

                        'n' -> out.append('\n')

                        'r' -> out.append('\r')

                        't' -> out.append('\t')

                        'u' -> {
                            if (at + HEX_DIGITS > text.length) fail("a short \\u escape")
                            val code = text.substring(at, at + HEX_DIGITS).toIntOrNull(HEX) ?: fail("a bad \\u escape")
                            out.append(code.toChar())
                            at += HEX_DIGITS
                        }

                        else -> fail("an unknown escape '\\$escape'")
                    }
                }

                char < ' ' -> fail("a control character inside a string")

                else -> out.append(char)
            }
        }
    }

    private fun number(): Any {
        val start = at
        if (peek() == '-') at++
        if (at >= text.length || !text[at].isDigit()) fail("unexpected '${if (at < text.length) text[at] else ' '}'")
        if (text[at] == '0') at++ else while (at < text.length && text[at].isDigit()) at++
        var fraction = false
        if (at < text.length && text[at] == '.') {
            fraction = true
            at++
            if (at >= text.length || !text[at].isDigit()) fail("a digit after '.'")
            while (at < text.length && text[at].isDigit()) at++
        }
        if (at < text.length && (text[at] == 'e' || text[at] == 'E')) {
            fraction = true
            at++
            if (at < text.length && (text[at] == '+' || text[at] == '-')) at++
            if (at >= text.length || !text[at].isDigit()) fail("a digit in the exponent")
            while (at < text.length && text[at].isDigit()) at++
        }
        val literal = text.substring(start, at)
        return if (fraction) literal.toDouble() else literal.toLongOrNull() ?: literal.toDouble()
    }

    companion object {
        private const val MAX_DEPTH = 512
        private const val HEX_DIGITS = 4
        private const val HEX = 16

        /** The value [text] holds; throws [JsonSyntaxError] when it is not exactly one well-formed JSON value. */
        fun parse(text: String): Any {
            val reader = JsonReader(text.removePrefix(""))
            val result = reader.value(0)
            reader.skipWhitespace()
            if (reader.at < reader.text.length) reader.fail("text after the value")
            return result
        }
    }
}
