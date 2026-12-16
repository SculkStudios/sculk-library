package studio.sculk.licensing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.CharacterCodingException

/** Keeps JSON syntax separate from the protocol's duplicate-name and integer rules. */
internal class StrictJson private constructor(private val text: String) {
    private var position = 0
    private var strict = true

    class Document(val fields: JsonObject, val strict: Boolean)

    // Nesting is limited by the byte budget, independent of the calling thread's stack size.
    private class Frame(val objectFrame: Boolean) {
        val fields = mutableMapOf<String, JsonElement>()
        val items = mutableListOf<JsonElement>()
        var key = ""
        val closing = if (objectFrame) '}' else ']'

        fun finish(): JsonElement = if (objectFrame) JsonObject(fields) else JsonArray(items)
    }

    private fun read(): Document? {
        whitespace()
        if (!take('{')) return null
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(true))
        while (true) {
            val frame = stack.last()
            whitespace()
            if (take(frame.closing)) {
                stack.removeLast()
                if (stack.isEmpty()) {
                    whitespace()
                    require(position == text.length)
                    return Document(JsonObject(frame.fields), strict)
                }
                add(stack.last(), frame.finish())
                continue
            }
            if (frame.items.isNotEmpty() || frame.fields.isNotEmpty()) {
                require(take(','))
                whitespace()
            }
            if (frame.objectFrame) {
                frame.key = string()
                whitespace()
                require(take(':'))
                whitespace()
            }
            when {
                take('{') -> stack.addLast(Frame(true))
                take('[') -> stack.addLast(Frame(false))
                else -> add(frame, primitive())
            }
        }
    }

    private fun add(frame: Frame, value: JsonElement) {
        if (frame.objectFrame) {
            if (frame.fields.put(frame.key, value) != null) strict = false
        } else {
            frame.items.add(value)
        }
    }

    private fun primitive(): JsonElement = when (text.getOrNull(position)) {
        '"' -> JsonPrimitive(string())
        't' -> literal("true", JsonPrimitive(true))
        'f' -> literal("false", JsonPrimitive(false))
        'n' -> literal("null", JsonNull)
        else -> number()
    }

    private fun literal(token: String, value: JsonPrimitive): JsonPrimitive {
        require(text.startsWith(token, position))
        position += token.length
        return value
    }

    private fun number(): JsonElement {
        val match = numberToken.matchAt(text, position) ?: throw IllegalArgumentException()
        position += match.value.length
        if (match.value == "-0" || match.value.any { it in ".eE" }) strict = false
        // Keep the original digits even when a number is too large to fit in a Long.
        return Json.parseToJsonElement(match.value)
    }

    private fun string(): String {
        require(take('"'))
        return buildString {
            while (!take('"')) {
                val char = next()
                require(char >= ' ')
                append(if (char == '\\') escape() else char)
            }
        }
    }

    private fun escape(): Char = when (val char = next()) {
        '"', '/', '\\' -> char

        'b' -> '\b'

        'f' -> '\u000C'

        'n' -> '\n'

        'r' -> '\r'

        't' -> '\t'

        'u' -> {
            var code = 0
            repeat(4) {
                val digit = next()
                require(digit in '0'..'9' || digit in 'a'..'f' || digit in 'A'..'F')
                code = code * 16 + digit.digitToInt(16)
            }
            code.toChar()
        }

        else -> throw IllegalArgumentException()
    }

    private fun next(): Char = text.getOrNull(position++) ?: throw IllegalArgumentException()

    private fun whitespace() {
        while (position < text.length && text[position] in " \t\r\n") position++
    }

    private fun take(char: Char): Boolean {
        if (text.getOrNull(position) != char) return false
        position++
        return true
    }

    companion object {
        private val numberToken = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

        fun readObject(bytes: ByteArray): Document? = try {
            StrictJson(bytes.decodeToString(throwOnInvalidSequence = true)).read()
        } catch (_: CharacterCodingException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
