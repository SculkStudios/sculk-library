package studio.sculk.config.admin

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.config.ConfigField
import studio.sculk.config.DecimalRange
import studio.sculk.config.SculkConfig
import studio.sculk.dialog.DialogInput
import studio.sculk.getOrThrow
import java.nio.file.Path

@Serializable
data class NumberSettings(@DecimalRange(min = 0.0, max = 1.0) val tax: Double = 0.1, val multiplier: Double = 1.5, val balance: Long = 0)

/** How the editor turns sliders and clicks into the text it saves. */
class ConfigAdminNumbersTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `an untouched slider saves nothing, however the file writes the number`() {
        assertNull(editedNumber(ConfigField.Kind.DECIMAL, "0.1", 0.1f))
        assertNull(editedNumber(ConfigField.Kind.DECIMAL, "1", 1f))
        assertNull(editedNumber(ConfigField.Kind.DECIMAL, "0.123456789", 0.123456789f))
        assertNull(editedNumber(ConfigField.Kind.WHOLE, "27", 27f))
    }

    @Test
    fun `a moved slider saves the float as written, without the noise of widening it`() {
        assertEquals("0.35", editedNumber(ConfigField.Kind.DECIMAL, "0.1", 0.35f))
        assertEquals("45", editedNumber(ConfigField.Kind.WHOLE, "27", 45f))
    }

    @Test
    fun `a whole setting beyond the integers a float holds exactly is edited as text`() {
        assertTrue(slides(ConfigField.Kind.WHOLE, 1.0..54.0))
        assertFalse(slides(ConfigField.Kind.WHOLE, 0.0..16_777_217.0))
        assertFalse(slides(ConfigField.Kind.WHOLE, 0.0..Long.MAX_VALUE.toDouble()))
        assertTrue(slides(ConfigField.Kind.DECIMAL, 0.0..1e30))
        assertFalse(slides(ConfigField.Kind.DECIMAL, 5.0..5.0))
    }

    @Test
    fun `a click on a number moves it by plain decimal text, exactly, and keeps it in range`() {
        val fields = SculkConfig.load<NumberSettings>(directory.resolve("numbers.yml")).getOrThrow().fields().associateBy { it.path }
        val tax = fields.getValue("tax")
        assertEquals("0.11", nudge(tax, "0.1", down = false, large = false))
        assertEquals("0.2", nudge(tax, "0.1", down = false, large = true))
        assertEquals("0", nudge(tax, "0.05", down = true, large = true))
        assertEquals("1", nudge(tax, "0.95", down = false, large = true))
        assertNull(nudge(tax, "1", down = false, large = false), "already at its bound")
        val multiplier = fields.getValue("multiplier")
        assertEquals("1.6", nudge(multiplier, "1.5", down = false, large = false))
        assertEquals("0.5", nudge(multiplier, "1.5", down = true, large = true))
        val balance = fields.getValue("balance")
        val next = nudge(balance, "9223372036854775806", down = false, large = false)
        assertEquals("9223372036854775807", next, "no rounding through a double")
    }

    @Test
    fun `a choice cycles both ways and wraps around`() {
        val choices = listOf("easy", "normal", "hard")
        assertEquals("hard", cycle(choices, "normal", back = false))
        assertEquals("easy", cycle(choices, "hard", back = false))
        assertEquals("hard", cycle(choices, "easy", back = true))
        assertEquals("easy", cycle(choices, "unknown", back = false))
        assertNull(cycle(emptyList(), "x", back = false))
    }

    @Test
    fun `a text setting longer than the old 256 limit gets a dialog input that holds it with room to grow`() {
        val long = "x".repeat(300)
        val limit = textLimit(long)
        assertEquals(556, limit)
        assertEquals(long, DialogInput.Text("f0", "motd", long, maxLength = limit ?: 0).initial)
        assertEquals(256, textLimit(""))
        assertEquals(32_767, textLimit("x".repeat(32_700)))
    }

    @Test
    fun `a text setting beyond the client's dialog limit is left to the file instead of failing`() {
        assertNull(textLimit("x".repeat(32_768)))
    }
}
