@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import com.code_intelligence.jazzer.junit.FuzzTest
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.fuzz.text
import studio.sculk.fuzz.withinBudget

class AmountsFuzzTest {
    @FuzzTest
    fun `typed amounts read exactly and write back no larger, or fail as invalid`(input: ByteArray) {
        withinBudget {
            when (val parsed = Amounts.DEFAULT.parse(text(input))) {
                is SculkFailure -> check(parsed is SculkFailure.InvalidInput) { "Expected invalid input, got $parsed" }

                is SculkResult.Success -> {
                    val compact = Amounts.DEFAULT.compact(parsed.value)
                    val reread = Amounts.DEFAULT.parse(compact)
                    check(reread is SculkResult.Success) { "'$compact', written from ${parsed.value}, does not read back." }
                    // Writing rounds toward zero, so a balance is never shown as more than it holds.
                    check(reread.value.abs() <= parsed.value.abs()) { "'$compact' reads as more than ${parsed.value}." }
                }
            }
        }
    }
}
