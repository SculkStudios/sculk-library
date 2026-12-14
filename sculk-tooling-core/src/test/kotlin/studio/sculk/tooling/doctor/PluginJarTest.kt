package studio.sculk.tooling.doctor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluginJarTest {
    private fun bytesOf(type: Class<*>): ByteArray =
        checkNotNull(type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")).use { it.readBytes() }

    private val sample = PluginJar.of(
        "shop.jar",
        mapOf(
            "studio/sculk/tooling/doctor/Licensed.class" to bytesOf(Licensed::class.java),
            "META-INF/versions/25/studio/sculk/tooling/doctor/Licensed.class" to bytesOf(Licensed::class.java),
            "plugin.yml" to "name: \"Shop\"\nversion: \"1.2.0\"\nmain: \"com.example.Shop\"\nlibraries:\n  - \"a:b:1\"\n".toByteArray(),
            "config.yml" to "greeting: hi\n".toByteArray(),
        ),
    )

    @Test
    fun `class names leave out versioned classes and use binary names`() {
        assertEquals(setOf("studio.sculk.tooling.doctor.Licensed"), sample.classNames)
        assertEquals(4, sample.entries.size)
    }

    @Test
    fun `the constant pool holds string literals and the class's own names`() {
        val strings = sample.strings("studio.sculk.tooling.doctor.Licensed")
        assertTrue("%%__USER__%%" in strings, strings.toString())
        assertTrue("studio/sculk/tooling/doctor/Licensed" in strings, strings.toString())
        assertTrue(sample.strings("com.example.Missing").isEmpty())
    }

    @Test
    fun `class versions are read from the class file header`() {
        assertEquals(65, sample.classVersion("studio.sculk.tooling.doctor.Licensed"))
        assertNull(sample.classVersion("com.example.Missing"))
    }

    @Test
    fun `metadata reads top-level scalars and leaves out lists`() {
        val metadata = checkNotNull(sample.metadata)
        assertEquals("plugin.yml", metadata.file)
        assertEquals("1.2.0", metadata.version)
        assertEquals("com.example.Shop", metadata.main)
        assertFalse("libraries" in metadata.values)
    }

    @Test
    fun `velocity metadata reads only the outermost object`() {
        val json = """{"id": "hub", "version": "2.0", "main": "com.example.Hub", "dependencies": [{"id": "luckperms", "optional": true}]}"""
        val metadata = MetadataFile.parse("velocity-plugin.json", json)
        assertEquals("2.0", metadata.version)
        assertEquals("hub", metadata.values["id"])
        assertEquals("com.example.Hub", metadata.main)
        assertFalse("optional" in metadata.values)
    }

    @Test
    fun `velocity metadata decodes every JSON string escape`() {
        val metadata = MetadataFile.parse("velocity-plugin.json", """{"name": "a\bb\fcA", "id": "hub"}""")
        assertEquals("a\bb\u000CcA", metadata.name)
    }

    @Test
    fun `velocity metadata that is not well-formed JSON has no values`() {
        assertEquals(emptyMap<String, String>(), MetadataFile.parse("velocity-plugin.json", """{"id": "hub", "name": "\uZZZZ"}""").values)
        assertEquals(emptyMap<String, String>(), MetadataFile.parse("velocity-plugin.json", """["hub"]""").values)
    }

    @Test
    fun `packages match as packages or paths`() {
        assertTrue(sample.hasPackage("studio.sculk"))
        assertTrue(sample.hasPackage("studio/sculk/tooling/"))
        assertFalse(sample.hasPackage("studio.sculkx"))
    }

    @Test
    fun `entries return copies, so a check cannot change what the next one reads`() {
        val bytes = checkNotNull(sample.bytes("config.yml"))
        bytes[0] = 'X'.code.toByte()
        assertEquals("greeting: hi\n", sample.text("config.yml"))
    }
}

object Licensed {
    const val PLACEHOLDER: String = "%%__USER__%%"

    fun user(): String = PLACEHOLDER + System.nanoTime()
}
