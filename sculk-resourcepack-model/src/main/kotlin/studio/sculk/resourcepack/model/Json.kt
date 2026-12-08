package studio.sculk.resourcepack.model

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * A JSON value. Every file the builder writes is a tree of these turned into text by [toJson], never text
 * pieced together, so no name or value can break out of its string.
 */
@SculkExperimental
public sealed class JsonValue {
    /** This value as compact JSON, or indented by two spaces when [pretty], keys in insertion order. */
    public fun toJson(pretty: Boolean = true): String = StringBuilder().also { JsonWriter(it, pretty).write(this, 0) }.toString()

    /** [toJson] with a final newline, as UTF-8: what a pack file holds. */
    public fun toBytes(): ByteArray = (toJson() + "\n").toByteArray(Charsets.UTF_8)

    override fun toString(): String = toJson(pretty = false)

    @SculkExperimental
    public companion object {
        /** The largest document [parse] reads, in characters. */
        public const val MAX_LENGTH: Int = 16 * 1024 * 1024

        /** How deep [parse] lets arrays and objects nest. */
        public const val MAX_DEPTH: Int = 128

        private val BYTE_ORDER_MARK = 0xFEFF.toChar().toString()

        /**
         * The value [text] holds, read strictly (RFC 8259: no comments, no trailing commas). Fails with
         * [SculkFailure.InvalidInput] for malformed JSON, a document over [MAX_LENGTH] characters or nested
         * deeper than [MAX_DEPTH].
         */
        public fun parse(text: String, source: String = "JSON"): SculkResult<JsonValue> {
            if (text.length > MAX_LENGTH) return SculkFailure.InvalidInput(source, "at most $MAX_LENGTH characters", "${text.length}")
            return try {
                SculkResult.success(JsonParser(text.removePrefix(BYTE_ORDER_MARK)).document())
            } catch (malformed: JsonParser.Malformed) {
                SculkFailure.InvalidInput(source, "well-formed JSON", malformed.message ?: "malformed")
            }
        }

        /** [parse] over UTF-8 [bytes]. */
        public fun parse(bytes: ByteArray, source: String = "JSON"): SculkResult<JsonValue> = parse(String(bytes, Charsets.UTF_8), source)
    }
}

/** A JSON object; keys keep the order they were added in. */
@SculkExperimental
public class JsonObject(entries: Map<String, JsonValue>) : JsonValue() {
    /** The members, in order. */
    public val entries: Map<String, JsonValue> = LinkedHashMap(entries)

    /** The member [key], or null. */
    public operator fun get(key: String): JsonValue? = entries[key]

    override fun equals(other: Any?): Boolean = other is JsonObject && other.entries == entries

    override fun hashCode(): Int = entries.hashCode()

    @SculkExperimental
    public companion object {
        /** An object of [entries], skipping those whose value is null, in the order given. */
        public fun of(vararg entries: Pair<String, JsonValue?>): JsonObject {
            val map = LinkedHashMap<String, JsonValue>()
            entries.forEach { (key, value) -> if (value != null) map[key] = value }
            return JsonObject(map)
        }
    }
}

/** An ordered list of values; two are equal when their items are. */
@SculkExperimental
public class JsonArray(items: List<JsonValue>) : JsonValue() {
    /** The items, in order. */
    public val items: List<JsonValue> = items.toList()

    override fun equals(other: Any?): Boolean = other is JsonArray && other.items == items

    override fun hashCode(): Int = items.hashCode()
}

/** A string value; two are equal when their text is. */
@SculkExperimental
public class JsonString(public val value: String) : JsonValue() {
    override fun equals(other: Any?): Boolean = other is JsonString && other.value == value

    override fun hashCode(): Int = value.hashCode()
}

/** A JSON number: whole numbers are written without a fraction, others as the shortest decimal that reads back. */
@SculkExperimental
public class JsonNumber private constructor(
    /** The value, a [Long] or a finite [Double]. */
    public val value: Number,
) : JsonValue() {
    /** The value as a double. */
    public val asDouble: Double get() = value.toDouble()

    override fun equals(other: Any?): Boolean = other is JsonNumber && other.asDouble == asDouble

    override fun hashCode(): Int = asDouble.hashCode()

    @SculkExperimental
    public companion object {
        /** The number [value]. */
        public fun of(value: Long): JsonNumber = JsonNumber(value)

        /** The number [value]. */
        public fun of(value: Int): JsonNumber = JsonNumber(value.toLong())

        /** The number [value]; whole values are kept whole. NaN and infinities throw [IllegalArgumentException]. */
        public fun of(value: Double): JsonNumber {
            require(value.isFinite()) { "JSON has no $value." }
            return if (value == Math.rint(value) && kotlin.math.abs(value) < WHOLE_LIMIT) JsonNumber(value.toLong()) else JsonNumber(value)
        }

        /** The number [value]; see the [Double] overload. */
        public fun of(value: Float): JsonNumber = of(value.toString().toDouble())

        private const val WHOLE_LIMIT = 1e15
    }
}

/** A boolean value; [TRUE] and [FALSE] are the only instances. */
@SculkExperimental
public class JsonBoolean private constructor(public val value: Boolean) : JsonValue() {
    @SculkExperimental
    public companion object {
        /** The one `true` instance. */
        public val TRUE: JsonBoolean = JsonBoolean(true)

        /** The one `false` instance. */
        public val FALSE: JsonBoolean = JsonBoolean(false)

        /** [TRUE] or [FALSE]. */
        public fun of(value: Boolean): JsonBoolean = if (value) TRUE else FALSE
    }
}

/** The one JSON `null` value, kept when written rather than dropped as a missing field. */
@SculkExperimental
public object JsonNull : JsonValue()

/** [this] as a [JsonString]. */
@SculkExperimental
public fun String.json(): JsonString = JsonString(this)

/** [this] as a [JsonNumber]. */
@SculkExperimental
public fun Int.json(): JsonNumber = JsonNumber.of(this)

/** [this] as a [JsonNumber]. */
@SculkExperimental
public fun Double.json(): JsonNumber = JsonNumber.of(this)

/** [this] as a [JsonNumber]. */
@SculkExperimental
public fun Float.json(): JsonNumber = JsonNumber.of(this)

/** [this] as a [JsonBoolean]. */
@SculkExperimental
public fun Boolean.json(): JsonBoolean = JsonBoolean.of(this)

/** [this] as a [JsonArray]. */
@SculkExperimental
public fun List<JsonValue>.json(): JsonArray = JsonArray(this)

private class JsonWriter(private val out: StringBuilder, private val pretty: Boolean) {
    fun write(value: JsonValue, depth: Int) {
        when (value) {
            is JsonObject -> container('{', '}', value.entries.entries.toList(), depth) { (key, member) ->
                string(key)
                out.append(if (pretty) ": " else ":")
                write(member, depth + 1)
            }

            is JsonArray -> container('[', ']', value.items, depth) { write(it, depth + 1) }

            is JsonString -> string(value.value)

            is JsonNumber -> out.append(value.value.toString())

            is JsonBoolean -> out.append(value.value)

            JsonNull -> out.append("null")
        }
    }

    private fun <T> container(open: Char, close: Char, items: List<T>, depth: Int, item: (T) -> Unit) {
        out.append(open)
        if (items.isEmpty()) {
            out.append(close)
            return
        }
        items.forEachIndexed { index, entry ->
            if (index > 0) out.append(',')
            if (pretty) newline(depth + 1)
            item(entry)
        }
        if (pretty) newline(depth)
        out.append(close)
    }

    private fun newline(depth: Int) {
        out.append('\n')
        repeat(depth) { out.append("  ") }
    }

    // Every character outside printable ASCII is escaped, so private-use glyphs survive any reader's encoding.
    private fun string(value: String) {
        out.append('"')
        value.forEach { char ->
            when {
                char == '"' -> out.append("\\\"")
                char == '\\' -> out.append("\\\\")
                char == '\n' -> out.append("\\n")
                char == '\t' -> out.append("\\t")
                char < ' ' || char.code > ASCII_MAX -> out.append("\\u").append(String.format("%04x", char.code))
                else -> out.append(char)
            }
        }
        out.append('"')
    }

    private companion object {
        const val ASCII_MAX = 0x7e
    }
}

private class JsonParser(private val text: String) {
    class Malformed(message: String) : Exception(message)

    private var at = 0

    fun document(): JsonValue {
        val value = value(0)
        whitespace()
        if (at < text.length) fail("text after the value")
        return value
    }

    private fun fail(problem: String): Nothing {
        val before = text.substring(0, at.coerceAtMost(text.length))
        throw Malformed("line ${before.count { it == '\n' } + 1}, column ${at - before.lastIndexOf('\n')}: $problem")
    }

    private fun whitespace() {
        while (at < text.length && text[at] in " \t\r\n") at++
    }

    private fun peek(): Char = if (at < text.length) text[at] else fail("unexpected end of input")

    private fun expect(char: Char) {
        if (peek() != char) fail("expected '$char', found '${peek()}'")
        at++
    }

    private fun value(depth: Int): JsonValue {
        if (depth > JsonValue.MAX_DEPTH) fail("nested deeper than ${JsonValue.MAX_DEPTH}")
        whitespace()
        return when (peek()) {
            '{' -> obj(depth)
            '[' -> array(depth)
            '"' -> JsonString(string())
            't' -> literal("true", JsonBoolean.TRUE)
            'f' -> literal("false", JsonBoolean.FALSE)
            'n' -> literal("null", JsonNull)
            else -> number()
        }
    }

    private fun literal(word: String, result: JsonValue): JsonValue {
        if (!text.startsWith(word, at)) fail("unexpected '${peek()}'")
        at += word.length
        return result
    }

    private fun obj(depth: Int): JsonObject {
        expect('{')
        val members = LinkedHashMap<String, JsonValue>()
        whitespace()
        if (peek() == '}') {
            at++
            return JsonObject(members)
        }
        while (true) {
            whitespace()
            if (peek() != '"') fail("expected a quoted key, found '${peek()}'")
            val key = string()
            whitespace()
            expect(':')
            members[key] = value(depth + 1)
            whitespace()
            when (peek()) {
                ',' -> at++

                '}' -> {
                    at++
                    return JsonObject(members)
                }

                else -> fail("expected ',' or '}', found '${peek()}'")
            }
        }
    }

    private fun array(depth: Int): JsonArray {
        expect('[')
        val items = ArrayList<JsonValue>()
        whitespace()
        if (peek() == ']') {
            at++
            return JsonArray(items)
        }
        while (true) {
            items.add(value(depth + 1))
            whitespace()
            when (peek()) {
                ',' -> at++

                ']' -> {
                    at++
                    return JsonArray(items)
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
                char == '\\' -> escape(out)
                char < ' ' -> fail("a control character inside a string")
                else -> out.append(char)
            }
        }
    }

    private fun escape(out: StringBuilder) {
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

    private fun number(): JsonNumber {
        val start = at
        if (peek() == '-') at++
        if (at >= text.length || text[at] !in DIGITS) fail("unexpected '${if (at < text.length) text[at] else ' '}'")
        if (text[at] == '0') at++ else digits()
        var fraction = false
        if (at < text.length && text[at] == '.') {
            fraction = true
            at++
            if (at >= text.length || text[at] !in DIGITS) fail("a digit after '.'")
            digits()
        }
        if (at < text.length && (text[at] == 'e' || text[at] == 'E')) {
            fraction = true
            at++
            if (at < text.length && (text[at] == '+' || text[at] == '-')) at++
            if (at >= text.length || text[at] !in DIGITS) fail("a digit in the exponent")
            digits()
        }
        val literal = text.substring(start, at)
        val whole = if (fraction) null else literal.toLongOrNull()
        val number = whole?.let { JsonNumber.of(it) } ?: literal.toDouble().takeIf { it.isFinite() }?.let { JsonNumber.of(it) }
        return number ?: fail("a number out of range")
    }

    private fun digits() {
        while (at < text.length && text[at] in DIGITS) at++
    }

    private companion object {
        const val HEX_DIGITS = 4
        const val HEX = 16

        // ASCII only: Char.isDigit also takes other scripts' digits, which toDouble then refuses by throwing.
        val DIGITS = '0'..'9'
    }
}
