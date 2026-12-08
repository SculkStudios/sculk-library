package studio.sculk.tooling.pack

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.tooling.doctor.Severity
import java.util.Properties

class PackBuildTest {
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a, 0x0a, 0)
    private val settings = PackSettings(PackFormatNumber(46), PackFormatNumber(97, 1))

    private fun pack(vararg files: Pair<String, String>): Map<String, ByteArray> = files.associate { (path, text) ->
        path to
            text.toByteArray()
    }

    private val good = pack(
        "assets/demo/models/item/ruby.json" to """{"parent": "minecraft:item/generated", "textures": {"layer0": "demo:item/ruby"}}""",
        "assets/demo/items/ruby.json" to """{"model": {"type": "minecraft:model", "model": "demo:item/ruby"}}""",
        "assets/demo/font/hud.json" to """{"providers": [{"type": "bitmap", "file": "demo:font/coin.png", "ascent": 8, "chars": [""]}]}""",
        "assets/demo/sounds.json" to
            """{"ui.click": {"sounds": ["demo:ui/click", {"name": "minecraft:block.note_block.hat", "type": "event"}]}}""",
    ) + mapOf(
        "assets/demo/textures/item/ruby.png" to png,
        "assets/demo/textures/font/coin.png" to png,
        "assets/demo/sounds/ui/click.ogg" to byteArrayOf(1, 2, 3),
    )

    @Test
    fun `the same files give the same zip and SHA-1 every time, whatever order they arrive in`() {
        val first = PackBuild.build(good, "Demo", settings)
        val second = PackBuild.build(good.entries.reversed().associate { it.key to it.value }, "Demo", settings)
        assertArrayEquals(first.zip, second.zip)
        assertEquals(first.sha1, second.sha1)
        assertEquals(PackBuild.sha1(first.zip), first.sha1)
        assertTrue(first.problems.isEmpty(), first.problems.toString())
    }

    @Test
    fun `a generated pack mcmeta serves 1_21_4 and 26_3 clients alike`() {
        val meta = PackFormats.mcmeta("Demo", PackFormatNumber(46), PackFormatNumber(97, 1))
        val parsed = JsonReader.parse(meta)
        assertEquals(PackFormatNumber(46)..PackFormatNumber(97, 1), PackFormats.declaredRange(parsed))
        assertTrue(meta.contains("\"pack_format\": 46"), meta)
        assertTrue(meta.contains("\"min_format\": [46, 0]") && meta.contains("\"max_format\": [97, 1]"), meta)
        assertFalse(PackFormats.mcmeta("New", PackFormatNumber(75), PackFormatNumber(97, 1)).contains("pack_format"))
    }

    @Test
    fun `broken references, bad JSON, bad paths and oversize files are errors`() {
        val broken = pack(
            "assets/demo/models/item/a.json" to
                """{"parent": "demo:item/missing", "textures": {"layer0": "demo:item/nope", "x": "#layer0"}}""",
            "assets/demo/items/a.json" to """{"model": {"type": "model", "model": "demo:item/gone"}}""",
            "assets/demo/font/f.json" to """{"providers": [{"type": "bitmap", "file": "demo:font/none.png", "chars": ["a"]}]}""",
            "assets/demo/sounds.json" to """{"x": {"sounds": ["demo:missing"]}}""",
            "assets/demo/models/bad.json" to "{\"a\": 1,}",
            "assets/Demo/textures/Up.png" to "not a png",
            "assets/demo/textures/big.png" to "x".repeat(32),
            "readme.txt" to "hi",
        )
        val problems = PackBuild.build(broken, "Demo", settings.copy(maxFileBytes = 16)).problems
        val errors = problems.filter { it.severity == Severity.ERROR }.map { it.toString() }
        listOf(
            "parent 'demo:item/missing'", "texture 'demo:item/nope'", "model 'demo:item/gone'", "bitmap 'demo:font/none.png'",
            "sound of 'x' 'demo:missing'", "not well-formed JSON: line 1, column 9", "namespace 'Demo'",
            "not a PNG", "over the 16-byte limit",
        ).forEach { expected -> assertTrue(errors.any { expected in it }, "$expected in $errors") }
        assertTrue(problems.any { it.severity == Severity.WARNING && it.path == "readme.txt" })
        assertFalse(errors.any { "layer0" in it && "#" in it })
    }

    @Test
    fun `a pack mcmeta that claims fewer formats than the plugin is a warning`() {
        val narrow = good + pack("pack.mcmeta" to """{"pack": {"description": "x", "pack_format": 46}}""")
        val problems = PackBuild.build(narrow, "Demo", settings).problems
        assertEquals(listOf("pack.mcmeta"), problems.map { it.path })
        assertEquals(Severity.WARNING, problems.single().severity)
    }

    @Test
    fun `every pinned Paper anchor has a pack format, and versions between anchors take the one below`() {
        System.getProperty("sculk.paperAnchors").split(',').forEach { assertTrue(it.substringBefore('-') in PackFormats.ANCHORS, it) }
        assertEquals(PackFormatNumber(46), PackFormats.forVersion("1.21.6"))
        assertEquals(PackFormatNumber(104), PackFormats.forVersion("27.1"))
        assertEquals(PackFormatNumber(97, 1), PackFormatNumber.parse("97.1"))
        assertThrows<IllegalArgumentException> { PackFormatNumber.parse("1.2.3") }
    }

    @Test
    fun `the jar descriptor is a properties file the runtime reads back`() {
        val text = PackBuild.descriptor("demo", "a".repeat(40), 12, "demo.zip", null)
        val properties = Properties().apply { load(text.reader()) }
        assertEquals("demo.zip", properties.getProperty("file"))
        assertEquals("12", properties.getProperty("size"))
        assertFalse(text.contains("#"))
    }
}
