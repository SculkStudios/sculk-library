package studio.sculk.command

import net.kyori.adventure.key.Key
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * How one argument is read. Platform modules map the built-in types onto their native argument
 * types, so the client validates and suggests; any other type travels as a string of its [shape]
 * and is parsed by [parse] on the server.
 */
@SculkStable
public interface ArgumentType<T : Any> {
    /** How much input the argument takes when a platform passes it as a string. */
    public val shape: ArgumentShape

    /** What a valid value looks like, for errors and help: `an integer from 1 to 64`. */
    public val expected: String

    /** Converts the text of one argument; a failure names what was expected and what was found. */
    public fun parse(text: String, source: CommandSource): SculkResult<T>

    /**
     * Offers completions for what the sender has typed of this argument. Runs on the thread that asks,
     * so it never blocks; a completion that needs a database belongs in a [SuggestionProvider].
     */
    public fun suggest(suggestions: Suggestions) {}
}

/** How much input an argument consumes. */
@SculkStable
public enum class ArgumentShape {
    /**
     * One unquoted word, as Brigadier reads it: only ASCII letters, digits and `_ - . +`. A value
     * with any other character, such as `#ff0000` or a URL, needs [QUOTABLE] or [GREEDY].
     */
    WORD,

    /** A word as [WORD] reads it, or a quoted string that may hold any character, spaces included. */
    QUOTABLE,

    /** The rest of the input; only valid as the last argument. */
    GREEDY,
}

/**
 * An argument type its platform reads with a native argument type, which defines its own syntax:
 * its text is not limited to the characters of [ArgumentShape.WORD], and [CommandDispatcher] hands
 * the whole token to [ArgumentType.parse].
 */
@SculkInternal
public interface NativeArgument

/** The argument types every platform maps natively. Sealed so a platform compiler handles each one. */
@SculkStable
public sealed class BuiltinArgument<T : Any> : ArgumentType<T> {
    protected fun invalid(found: String): SculkResult<T> = SculkFailure.InvalidInput("argument", expected, "'$found'")

    /** Reads exactly `true` or `false`, in lower case. */
    @SculkStable
    public class BooleanArgument internal constructor() : BuiltinArgument<Boolean>() {
        override val shape: ArgumentShape get() = ArgumentShape.WORD
        override val expected: String get() = "true or false"

        /** Exactly `true` or `false`; Brigadier's boolean is case-sensitive. */
        override fun parse(text: String, source: CommandSource): SculkResult<Boolean> = when (text) {
            "true" -> SculkResult.success(true)
            "false" -> SculkResult.success(false)
            else -> invalid(text)
        }

        override fun suggest(suggestions: Suggestions) {
            suggestions.addAll(listOf("true", "false"))
        }
    }

    /** Reads a whole number from [min] to [max]. */
    @SculkStable
    public class IntegerArgument internal constructor(public val min: Int, public val max: Int) : BuiltinArgument<Int>() {
        override val shape: ArgumentShape get() = ArgumentShape.WORD
        override val expected: String get() = "a whole number${rangeText(min, max, Int.MIN_VALUE, Int.MAX_VALUE)}"

        override fun parse(text: String, source: CommandSource): SculkResult<Int> {
            val value = if (WHOLE_NUMBER.matches(text)) text.toIntOrNull() else null
            return if (value != null && value in min..max) SculkResult.success(value) else invalid(text)
        }
    }

    /** Reads a whole number from [min] to [max], as a `Long`. */
    @SculkStable
    public class LongArgument internal constructor(public val min: Long, public val max: Long) : BuiltinArgument<Long>() {
        override val shape: ArgumentShape get() = ArgumentShape.WORD
        override val expected: String get() = "a whole number${rangeText(min, max, Long.MIN_VALUE, Long.MAX_VALUE)}"

        override fun parse(text: String, source: CommandSource): SculkResult<Long> {
            val value = if (WHOLE_NUMBER.matches(text)) text.toLongOrNull() else null
            return if (value != null && value in min..max) SculkResult.success(value) else invalid(text)
        }
    }

    /** Reads a finite decimal number from [min] to [max]. */
    @SculkStable
    public class DoubleArgument internal constructor(public val min: Double, public val max: Double) : BuiltinArgument<Double>() {
        override val shape: ArgumentShape get() = ArgumentShape.WORD
        override val expected: String get() = "a number${rangeText(min, max, -Double.MAX_VALUE, Double.MAX_VALUE)}"

        override fun parse(text: String, source: CommandSource): SculkResult<Double> {
            // DECIMAL admits only what toDouble parses, so toDoubleOrNull would only validate the text a second time.
            val value = if (DECIMAL.matches(text)) text.toDouble() else null
            return if (value != null && value.isFinite() && value in min..max) SculkResult.success(value) else invalid(text)
        }
    }

    /** Text of the given [shape], optionally limited in length and to a pattern. */
    @SculkStable
    public class StringArgument internal constructor(
        override val shape: ArgumentShape,
        public val maxLength: Int,
        public val pattern: Regex?,
    ) : BuiltinArgument<String>() {
        override val expected: String
            get() = when (shape) {
                ArgumentShape.WORD -> "a word"
                ArgumentShape.QUOTABLE -> "a word or quoted text"
                ArgumentShape.GREEDY -> "text"
            } + (if (maxLength < Int.MAX_VALUE) " of at most $maxLength characters" else "") +
                (pattern?.let { " matching ${it.pattern}" }.orEmpty())

        override fun parse(text: String, source: CommandSource): SculkResult<String> = when {
            text.isEmpty() -> invalid(text)
            text.length > maxLength -> invalid(text)
            pattern != null && !pattern.matches(text) -> invalid(text)
            else -> SculkResult.success(text)
        }
    }

    /**
     * One of a fixed set of words, each standing for a value; each choice is a word as
     * [ArgumentShape.WORD] reads it. When [ignoreCase] is true the words are kept in lower case and
     * matched without regard to case, so two that differ only in case are refused; the platforms carry
     * the argument as a word and check it on the server. When false the words are matched exactly, as
     * vanilla matches `/gamemode creative`, and up to [MAX_LITERALS] of them become words of the
     * command tree itself, so the client underlines a wrong one as it is typed.
     */
    @SculkStable
    public class ChoiceArgument<T : Any> internal constructor(
        choices: Map<String, T>,
        public val ignoreCase: Boolean = true,
        descriptions: Map<String, String> = emptyMap(),
    ) : BuiltinArgument<T>() {
        public val choices: Map<String, T> = if (ignoreCase) choices.mapKeys { it.key.lowercase() } else choices.toMap()

        /** A MiniMessage template per word, shown as the word's suggestion tooltip and in help. */
        public val descriptions: Map<String, String> = if (ignoreCase) descriptions.mapKeys { it.key.lowercase() } else descriptions.toMap()

        init {
            require(this.choices.isNotEmpty()) { "A choice argument needs at least one choice." }
            require(this.choices.size == choices.size) {
                val clashes = choices.keys.groupBy { it.lowercase() }.values.filter { it.size > 1 }
                "Choices ${clashes.joinToString { it.joinToString(" and ") }} differ only in case."
            }
            require(this.choices.keys.all(::isUnquotedWord)) { "Choices are single words of letters, digits, '_', '-', '.' or '+'." }
        }

        override val shape: ArgumentShape get() = ArgumentShape.WORD
        override val expected: String get() = "one of ${choices.keys.joinToString()}"

        override fun parse(text: String, source: CommandSource): SculkResult<T> =
            choices[if (ignoreCase) text.lowercase() else text]?.let { SculkResult.success(it) } ?: invalid(text)

        @SculkStable
        public companion object {
            /** The most words a case-sensitive choice compiles to; a larger one stays a word the server checks. */
            public const val MAX_LITERALS: Int = 64
        }

        override fun suggest(suggestions: Suggestions) {
            choices.keys.forEach { word ->
                val description = descriptions[word]
                if (description == null) suggestions.add(word) else suggestions.add(word, description)
            }
        }
    }

    /** Reads a UUID in its hyphenated form. */
    @SculkStable
    public class UuidArgument internal constructor() : BuiltinArgument<UUID>() {
        override val shape: ArgumentShape get() = ArgumentShape.WORD
        override val expected: String get() = "a UUID"

        override fun parse(text: String, source: CommandSource): SculkResult<UUID> = try {
            SculkResult.success(UUID.fromString(text))
        } catch (_: IllegalArgumentException) {
            invalid(text)
        }
    }

    /**
     * A namespaced key such as `minecraft:stone`; a bare value takes the `minecraft` namespace, as the
     * game does. Paper reads keys natively. Velocity has no key type and reads a word, which cannot
     * hold `:` or `/`, so on a proxy only a bare value such as `stone` is accepted.
     */
    @SculkStable
    public class KeyArgument internal constructor() : BuiltinArgument<Key>() {
        override val shape: ArgumentShape get() = ArgumentShape.WORD
        override val expected: String get() = "a key such as minecraft:stone"

        // Checked before Key.key, which reports some invalid keys with StringIndexOutOfBoundsException instead of
        // InvalidKeyException while building its message.
        override fun parse(text: String, source: CommandSource): SculkResult<Key> =
            if (Key.parseable(text)) SculkResult.success(Key.key(text)) else invalid(text)
    }

    /** A finite duration written as units such as `90s`, `5m`, `1h30m` or `2d`, between [min] and [max]. */
    @SculkStable
    public class DurationArgument internal constructor(public val min: Duration, public val max: Duration) : BuiltinArgument<Duration>() {
        override val shape: ArgumentShape get() = ArgumentShape.WORD
        override val expected: String
            get() = "a duration such as 90s, 5m or 1h30m" + if (max < Duration.INFINITE) " up to $max" else ""

        override fun parse(text: String, source: CommandSource): SculkResult<Duration> {
            val parts = DURATION_PART.findAll(text.lowercase()).toList()
            if (parts.isEmpty() || parts.sumOf { it.value.length } != text.length) return invalid(text)
            var total = Duration.ZERO
            for (part in parts) {
                val amount = part.groupValues[1].toLongOrNull() ?: return invalid(text)
                total += when (part.groupValues[2]) {
                    "s" -> amount.seconds
                    "m" -> amount.minutes
                    "h" -> amount.hours
                    else -> amount.days
                }
            }
            // Amounts too large for a Duration saturate to INFINITE rather than failing.
            return if (total.isFinite() && total in min..max) SculkResult.success(total) else invalid(text)
        }

        /** Completes a number that still needs its unit: `5` offers `5s`, `5m`, `5h` and `5d`. */
        override fun suggest(suggestions: Suggestions) {
            val typed = suggestions.partial
            if (!AWAITING_UNIT.matches(typed.lowercase())) return
            UNITS.forEach { unit -> suggestions.add(typed + unit) }
        }

        private companion object {
            val DURATION_PART = Regex("""(\d+)([smhd])""")
            val AWAITING_UNIT = Regex("""(\d+[smhd])*\d+""")
            val UNITS = listOf("s", "m", "h", "d")
        }
    }
}

/** True when the platforms compile this choice into one literal per word, which the client validates. */
@SculkInternal
public val BuiltinArgument.ChoiceArgument<*>.compilesToLiterals: Boolean get() = !ignoreCase &&
    choices.size <= BuiltinArgument.ChoiceArgument.MAX_LITERALS

/**
 * True when every platform's client checks this type as it is typed: Brigadier's own numbers and booleans, plain
 * strings, choices compiled to literals and the platform's native types. Paper reads UUIDs and keys natively as well.
 */
internal fun ArgumentType<*>.checkedByClient(): Boolean = when (this) {
    is BuiltinArgument.BooleanArgument, is BuiltinArgument.IntegerArgument, is BuiltinArgument.LongArgument,
    is BuiltinArgument.DoubleArgument, is BuiltinArgument.UuidArgument, is BuiltinArgument.KeyArgument, is NativeArgument,
    -> true

    is BuiltinArgument.StringArgument -> maxLength == Int.MAX_VALUE && pattern == null

    is BuiltinArgument.ChoiceArgument<*> -> compilesToLiterals

    else -> false
}

/**
 * Offers [type]'s completions, and when it has none for text the sender has typed that [type] refuses, offers that
 * text back with the invalid-argument message as its tooltip: the as-you-type error a client cannot show for an
 * argument it receives as a plain string.
 */
@SculkInternal
public fun suggestOrExplain(argument: String, type: ArgumentType<*>, suggestions: Suggestions, messages: CommandMessages) {
    type.suggest(suggestions)
    val typed = suggestions.partial
    if (suggestions.offered.isNotEmpty() || typed.isEmpty()) return
    val failure = type.parse(typed, suggestions.source) as? SculkFailure.InvalidInput ?: return
    suggestions.add(typed, CommandResult.InvalidArgument(argument, failure.expected, failure.received).message(suggestions.text, messages))
}

// Brigadier reads a number from `0-9 . -` only, so `+5`, `1e3`, `NaN`, `0x1F` and `5d` fail on a server.
private val WHOLE_NUMBER = Regex("-?[0-9]+")
private val DECIMAL = Regex("""-?([0-9]+(\.[0-9]*)?|\.[0-9]+)""")

/** True when [char] may appear in an unquoted word; Brigadier's `StringReader.isAllowedInUnquotedString`. */
internal fun isUnquotedChar(char: Char): Boolean =
    char in '0'..'9' || char in 'A'..'Z' || char in 'a'..'z' || char == '_' || char == '-' || char == '.' || char == '+'

/** True when [word] is a non-empty word a server reads unquoted. */
internal fun isUnquotedWord(word: String): Boolean = word.isNotEmpty() && word.all(::isUnquotedChar)

private fun <T : Comparable<T>> rangeText(min: T, max: T, floor: T, ceiling: T): String = when {
    min == floor && max == ceiling -> ""
    max == ceiling -> " of at least $min"
    min == floor -> " of at most $max"
    else -> " from $min to $max"
}
