@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/** Roman numerals from 1 to 3999, `I` to `MMMCMXCIX`, for levels, tiers and ranks. */
@SculkExperimental
public object RomanNumerals {
    /** The largest number a Roman numeral writes without overlines. */
    public const val MAX: Int = 3999

    private val SYMBOLS = listOf(
        1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC",
        50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I",
    )
    private val SHAPE = Regex("[IVXLCDM]{1,15}")

    /** [number] in Roman numerals: `4` is `IV`, `1994` is `MCMXCIV`. Throws [IllegalArgumentException] outside 1 to [MAX]. */
    public fun write(number: Int): String {
        require(number in 1..MAX) { "Roman numerals write 1 to $MAX, not $number." }
        var rest = number
        return buildString {
            for ((value, symbol) in SYMBOLS) {
                while (rest >= value) {
                    append(symbol)
                    rest -= value
                }
            }
        }
    }

    /**
     * Reads a Roman numeral in its standard form, in either case: `XIV` or `xiv` is 14. A numeral in a
     * form [write] would not produce, such as `IIII` or `IC`, is an [SculkFailure.InvalidInput].
     */
    public fun parse(text: String): SculkResult<Int> {
        val numeral = text.trim().uppercase()
        if (!SHAPE.matches(numeral)) return invalid(text)
        var index = 0
        var total = 0
        for ((value, symbol) in SYMBOLS) {
            while (numeral.startsWith(symbol, index)) {
                total += value
                index += symbol.length
            }
        }
        // The greedy read accepts anything it can consume; only the canonical spelling round-trips.
        if (index != numeral.length || total !in 1..MAX || write(total) != numeral) return invalid(text)
        return SculkResult.success(total)
    }

    private fun invalid(text: String): SculkResult<Int> =
        SculkFailure.InvalidInput("Roman numeral", "a numeral from I to MMMCMXCIX, such as XIV", "'${text.take(32)}'")
}

/** This number in Roman numerals: `14.toRoman()` is `XIV`. Throws [IllegalArgumentException] outside 1 to 3999. */
@SculkExperimental
public fun Int.toRoman(): String = RomanNumerals.write(this)
