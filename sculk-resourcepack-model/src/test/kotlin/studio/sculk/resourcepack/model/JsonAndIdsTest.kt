package studio.sculk.resourcepack.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.getOrThrow

class JsonAndIdsTest {
    @Test
    fun `a value containing quotes, backslashes and newlines cannot break out of its string`() {
        val hostile = "\"}, \"injected\": {\"\\\n"
        val written = JsonObject.of("key" to hostile.json()).toJson(pretty = false)
        assertEquals(hostile, ((JsonValue.parse(written).getOrThrow() as JsonObject)["key"] as JsonString).value)
        assertEquals(1, (JsonValue.parse(written).getOrThrow() as JsonObject).entries.size)
    }

    @Test
    fun `parsed JSON writes back to an equal value`() {
        val text = """{"a":[1,2.5,-3e2,true,false,null,"x\u00e9"],"b":{}}"""
        val value = JsonValue.parse(text).getOrThrow()
        assertEquals(value, JsonValue.parse(value.toJson()).getOrThrow())
    }

    @Test
    fun `malformed, trailing-comma and too-deep documents fail instead of throwing`() {
        listOf("{", "{\"a\":1,}", "[1] 2", "// c\n{}", "[".repeat(JsonValue.MAX_DEPTH + 2)).forEach { text ->
            assertTrue(JsonValue.parse(text) is SculkFailure.InvalidInput, text.take(20))
        }
    }

    // Regression, found by fuzzing: digits of other scripts were read as a number and then threw NumberFormatException.
    @Test
    fun `a number written with digits of another script fails as invalid input instead of throwing`() {
        listOf("[1.٣]", "١", "1e٢", "-٩").forEach { text ->
            assertTrue(JsonValue.parse(text) is SculkFailure.InvalidInput, text)
        }
    }

    @Test
    fun `NaN and infinities are refused as JSON numbers`() {
        assertThrows<IllegalArgumentException> { JsonNumber.of(Double.NaN) }
        assertThrows<IllegalArgumentException> { JsonNumber.of(Double.POSITIVE_INFINITY) }
    }

    @Test
    fun `resource ids refuse traversal, absolute paths, upper case and backslashes`() {
        listOf("demo:../x", "demo:a/../../b", "demo:/abs", "demo:a//b", "demo:a/", "Demo:x", "demo:a\\b", "..:x", "demo:", ":x")
            .forEach { id -> assertTrue(ResourceId.parse(id) is SculkFailure, id) }
        assertEquals("minecraft:item/stick", ResourceId.of("item/stick").toString())
        assertEquals("assets/demo/models/item/ruby.json", ResourceId.of("demo:item/ruby").file("models", ".json"))
    }

    @Test
    fun `safe pack paths are relative with no dot segments, drive letters or backslashes`() {
        listOf("../x", "a/../../b", "/etc/passwd", "C:/x", "a\\b", "a//b", "./a", "").forEach { assertFalse(PackLimits.isSafePath(it), it) }
        assertTrue(PackLimits.isSafePath("assets/demo/textures/a.png"))
    }

    @Test
    fun `a pack format prints without a zero minor and orders by major then minor`() {
        assertEquals("46", PackFormatNumber(46).toString())
        assertEquals("97.1", PackFormatNumber.parse("97.1").toString())
        assertTrue(PackFormatNumber(97, 1) > PackFormatNumber(97))
        assertTrue(SculkResult.success(1).getOrThrow() == 1)
    }
}
