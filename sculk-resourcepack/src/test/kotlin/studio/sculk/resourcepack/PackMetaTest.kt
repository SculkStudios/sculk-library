package studio.sculk.resourcepack

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow

class PackMetaTest {
    // Copied from the version.json in the Paper 1.21.4, 1.21.11 and 26.3 server jars.
    private val v1214 = """{"id":"1.21.4","pack_version":{"resource":46,"data":61},"java_version":21}"""
    private val v12111 = """{"id":"1.21.11","pack_version":{"resource_major":75,"resource_minor":0,"data_major":94,"data_minor":1}}"""
    private val v263 = """{"id":"26.3","pack_version":{"resource_major":97,"resource_minor":1,"data_major":121,"data_minor":0}}"""

    @Test
    fun `the server's format comes from version json in both of its shapes`() {
        assertEquals(PackFormat(46), PackFormat.fromVersionJson(v1214).getOrThrow())
        assertEquals(PackFormat(75, 0), PackFormat.fromVersionJson(v12111).getOrThrow())
        assertEquals(PackFormat(97, 1), PackFormat.fromVersionJson(v263).getOrThrow())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, PackFormat.fromVersionJson("""{"id":"x"}"""))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, PackFormat.fromVersionJson("not json {"))
    }

    @Test
    fun `formats order by major then minor and only newer ones have ranges`() {
        assertTrue(PackFormat(97, 1) > PackFormat(97, 0))
        assertTrue(PackFormat(88) < PackFormat(97, 0))
        assertFalse(PackFormat(64).hasRanges)
        assertTrue(PackFormat(65).hasRanges)
        assertTrue(PackFormatRange(PackFormat(46), PackFormat(97, 1)).includes(PackFormat(75)))
        assertThrows(IllegalArgumentException::class.java) { PackFormatRange(PackFormat(97), PackFormat(46)) }
    }

    @Test
    fun `a pack for an old client alone writes only pack_format and supported_formats`() {
        val pack = parse(PackMeta("Old", PackFormatRange(PackFormat(46))).toJson()).getAsJsonObject("pack")
        assertEquals(46, pack["pack_format"].asInt)
        assertEquals(46, pack.getAsJsonObject("supported_formats")["max_inclusive"].asInt)
        assertNull(pack["min_format"])
        assertNull(pack["max_format"])
    }

    @Test
    fun `a pack for new clients alone writes only min_format and max_format with minors`() {
        val pack = parse(PackMeta("New", PackFormatRange(PackFormat(69), PackFormat(97, 1))).toJson()).getAsJsonObject("pack")
        assertEquals("[69,0]", pack["min_format"].toString())
        assertEquals("[97,1]", pack["max_format"].toString())
        assertNull(pack["pack_format"])
        assertNull(pack["supported_formats"])
    }

    @Test
    fun `a pack spanning 1_21_4 to 26_3 writes both pairs so every client reads it`() {
        val meta = PackMeta(
            "Both",
            PackFormatRange(PackFormat(46), PackFormat(97, 1)),
            listOf(
                PackOverlay("legacy", PackFormatRange(PackFormat(46), PackFormat(64))),
                PackOverlay("modern", PackFormatRange(PackFormat(69), PackFormat(97, 1))),
            ),
        )
        val json = meta.toJson()
        val root = parse(json)
        val pack = root.getAsJsonObject("pack")
        assertEquals("Both", pack["description"].asString)
        assertEquals(46, pack["pack_format"].asInt)
        assertEquals(97, pack.getAsJsonObject("supported_formats")["max_inclusive"].asInt)
        assertEquals("[46,0]", pack["min_format"].toString())
        assertEquals("[97,1]", pack["max_format"].toString())
        val entries = root.getAsJsonObject("overlays").getAsJsonArray("entries").map { it.asJsonObject }
        assertEquals(64, entries[0].getAsJsonObject("formats")["max_inclusive"].asInt)
        assertNull(entries[0]["min_format"])
        assertNull(entries[1]["formats"])
        assertEquals("[69,0]", entries[1]["min_format"].toString())
        assertEquals(json, meta.toJson())
    }

    @Test
    fun `a zip of the same files is the same bytes and refuses unsafe paths`() {
        val files = PackFiles.of(mapOf("pack.mcmeta" to "{}".toByteArray(), "assets/minecraft/font/default.json" to "{}".toByteArray()))
        assertArrayEquals(
            files.toZip(),
            PackFiles.of(
                mapOf(
                    "assets/minecraft/font/default.json" to "{}".toByteArray(),
                    "pack.mcmeta" to "{}".toByteArray(),
                ),
            ).toZip(),
        )
        assertEquals(files.paths, PackFiles.fromZip(files.toZip()).getOrThrow().paths)
        assertThrows(IllegalArgumentException::class.java) { PackFiles.of(mapOf("../evil" to ByteArray(0))) }
        assertThrows(IllegalArgumentException::class.java) { PackFiles.of(mapOf("/abs" to ByteArray(0))) }
    }

    private fun parse(json: String): JsonObject = JsonParser.parseString(json).asJsonObject
}
