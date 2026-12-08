package studio.sculk.command

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.text.Amounts
import java.math.BigDecimal
import kotlin.time.Duration

/**
 * The built-in argument types as values, for value flags and custom argument wrappers:
 * `flag("amount", Arguments.integer(1, 64))`. Arguments themselves are declared with the matching
 * [CommandBuilder] functions.
 */
@SculkStable
public object Arguments {
    /** Exactly `true` or `false`, in lower case. */
    public fun boolean(): ArgumentType<Boolean> = BuiltinArgument.BooleanArgument()

    /** A whole number from [min] to [max], written as digits with an optional leading `-`. Throws when [min] is above [max]. */
    public fun integer(min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): ArgumentType<Int> {
        require(min <= max) { "min $min is above max $max." }
        return BuiltinArgument.IntegerArgument(min, max)
    }

    /** A whole number from [min] to [max], written as [integer] reads one. Throws when [min] is above [max]. */
    public fun long(min: Long = Long.MIN_VALUE, max: Long = Long.MAX_VALUE): ArgumentType<Long> {
        require(min <= max) { "min $min is above max $max." }
        return BuiltinArgument.LongArgument(min, max)
    }

    /**
     * A finite number from [min] to [max], written as plain decimals such as `12`, `-0.5` or `.5`;
     * exponents, `NaN`, `Infinity`, hex and suffixes are refused. Throws when [min] is above [max].
     */
    public fun double(min: Double = -Double.MAX_VALUE, max: Double = Double.MAX_VALUE): ArgumentType<Double> {
        require(min <= max) { "min $min is above max $max." }
        return BuiltinArgument.DoubleArgument(min, max)
    }

    /**
     * One word of letters, digits and `_ - . +`, at most [maxLength] characters and matching
     * [pattern] in full when given. A value that needs other characters cannot be a word.
     */
    public fun word(maxLength: Int = Int.MAX_VALUE, pattern: Regex? = null): ArgumentType<String> =
        BuiltinArgument.StringArgument(ArgumentShape.WORD, maxLength, pattern)

    /**
     * One of the keys of [choices], read as its value. Each key is a word of letters, digits and
     * `_ - . +`; see [BuiltinArgument.ChoiceArgument] for what [ignoreCase] changes.
     */
    public fun <T : Any> choice(choices: Map<String, T>, ignoreCase: Boolean = true): ArgumentType<T> =
        BuiltinArgument.ChoiceArgument(choices, ignoreCase)

    /**
     * An amount written plainly or compactly, `250`, `1.5k` or `2m`, read exactly as a [BigDecimal]
     * and kept from [min] to [max] where given. Throws when [min] is above [max].
     */
    @SculkExperimental
    public fun amount(min: BigDecimal? = null, max: BigDecimal? = null, amounts: Amounts = Amounts.DEFAULT): ArgumentType<BigDecimal> {
        require(min == null || max == null || min <= max) { "min $min is above max $max." }
        return AmountArgument(min, max, amounts)
    }

    /**
     * One of [values], written as [display] names it, lower case by default, and read as the
     * constant. [describe] gives a tooltip template per constant; return null for none. With
     * [ignoreCase] false the client underlines a wrong name as it is typed; see
     * [BuiltinArgument.ChoiceArgument]. Two constants that display alike throw.
     */
    public fun <E : Enum<E>> enum(
        values: Collection<E>,
        ignoreCase: Boolean = true,
        display: (E) -> String = { it.name.lowercase() },
        describe: (E) -> String? = { null },
    ): ArgumentType<E> {
        val words = values.associateBy(display)
        require(words.size == values.size) { "Two constants of ${values.first().declaringJavaClass.simpleName} display as the same word." }
        val descriptions = values.mapNotNull { value -> describe(value)?.let { display(value) to it } }.toMap()
        return BuiltinArgument.ChoiceArgument(words, ignoreCase, descriptions)
    }

    /**
     * One of the keys [choices] gives for the sender, ignoring case, read as its value: worlds the
     * sender may visit, kits they own. [choices] runs on the thread that parses or suggests, so it
     * reads memory, never a database.
     */
    public fun <T : Any> choice(choices: (CommandSource) -> Map<String, T>): ArgumentType<T> = DynamicChoiceArgument(choices)

    /** A UUID in its usual hyphenated form. */
    public fun uuid(): ArgumentType<java.util.UUID> = BuiltinArgument.UuidArgument()

    /** A namespaced key; see [BuiltinArgument.KeyArgument] for how each platform reads it. */
    public fun key(): ArgumentType<net.kyori.adventure.key.Key> = BuiltinArgument.KeyArgument()

    /**
     * A finite duration such as `90s` or `1h30m`, from [min] to [max]; the default [max] leaves it
     * unbounded. Throws when [min] is above [max].
     */
    public fun duration(min: Duration = Duration.ZERO, max: Duration = Duration.INFINITE): ArgumentType<Duration> {
        require(min <= max) { "min $min is above max $max." }
        return BuiltinArgument.DurationArgument(min, max)
    }
}
