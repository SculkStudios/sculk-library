package studio.sculk.dialog

import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.text.Amounts
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.math.RoundingMode

@OptIn(SculkExperimental::class)
class AmountInputTest {
    // Only carried by the response, never called.
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, _, _ ->
        error("the response must not call the player")
    } as Player

    private val form = dialog("Sell") {
        amount("price", "Price", min = BigDecimal.ONE, max = BigDecimal("1000000"), initial = BigDecimal("10000"))
        button("Sell")
    }

    private fun answer(typed: Any?) = DialogResponse(player, form, mapOf("price" to typed), form.buttons.first())

    @Test
    fun `an amount typed compactly reads back exactly`() {
        assertEquals(BigDecimal("1500"), answer("1.5k").amount("price"))
        assertEquals(BigDecimal("250"), answer("250").amount("price"))
        assertEquals(BigDecimal("1000000"), answer("1M").amount("price"))
    }

    @Test
    fun `an untouched field gives back the amount it started with, however compact form would round it`() {
        listOf("1999", "1500", "1234567.89", "-1999", "0.001", "0", "1000000").map(::BigDecimal).forEach { amount ->
            val sell = dialog("Sell") {
                amount("price", "Price", min = amount, initial = amount)
                button("Sell")
            }
            val shown = (sell.inputs.single() as DialogInput.Amount).initialText
            val read = DialogResponse(player, sell, mapOf("price" to shown), sell.buttons.first()).amount("price")
            assertEquals(0, read?.compareTo(amount), "$amount shown as $shown")
        }
        assertEquals("1.5k", DialogInput.Amount("price", "Price", initial = BigDecimal("1500")).initialText)
        assertEquals("1999", DialogInput.Amount("price", "Price", initial = BigDecimal("1999")).initialText)
    }

    @Test
    fun `an initial amount the field cannot hold exactly is refused where it is declared`() {
        listOf("1E-70", "1E+200", "1E-2000000000", "1E+2000000000").map(::BigDecimal).forEach { amount ->
            assertThrows<IllegalArgumentException>("$amount") { DialogInput.Amount("price", "Price", initial = amount) }
        }
        val wordy = Amounts(suffixes = listOf("k".repeat(70)))
        assertEquals("1500", DialogInput.Amount("price", "Price", initial = BigDecimal("1500"), amounts = wordy).initialText)
        val strict = Amounts(rounding = RoundingMode.UNNECESSARY)
        assertEquals("1999", DialogInput.Amount("price", "Price", initial = BigDecimal("1999"), amounts = strict).initialText)
    }

    @Test
    fun `an amount that is missing, not an amount or out of range reads as null`() {
        listOf(null, 5, "lots", "0", "2m", "-5k").forEach { assertNull(answer(it).amount("price"), "$it") }
    }

    @Test
    fun `an amount longer than the field takes reads as null without being parsed`() {
        val padded = "0".repeat(DialogInput.Amount("price", "Price").maxLength) + "250"
        assertNull(answer(padded).amount("price"))
        assertNull(answer("1" + "0".repeat(100_000)).amount("price"))
    }

    @Test
    fun `an amount input fails where it is declared when its bounds cannot hold`() {
        assertThrows<IllegalArgumentException> { DialogInput.Amount("price", "Price", min = BigDecimal.TEN, max = BigDecimal.ONE) }
        assertThrows<IllegalArgumentException> { DialogInput.Amount("price", "Price", max = BigDecimal.TEN, initial = BigDecimal("11")) }
    }

    @Test
    fun `asking for an amount from another kind of input is a programming error`() {
        val other = dialog("Name") {
            text("price", "Price")
            button("Ok")
        }
        assertThrows<IllegalArgumentException> { DialogResponse(player, other, emptyMap(), other.buttons.first()).amount("price") }
    }
}
