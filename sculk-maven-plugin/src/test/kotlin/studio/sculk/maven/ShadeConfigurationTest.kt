package studio.sculk.maven

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.tooling.PluginLayout
import studio.sculk.tooling.doctor.Relocation

class ShadeConfigurationTest {
    @Test
    fun `the printed configuration relocates what Sculk relocates and reads back as the same relocations`() {
        val relocations = PluginLayout.relocations("com.example.hub.libs")
        val xml = ShadeConfiguration.pluginXml(emptyList(), relocations, "com.example.hub")
        assertTrue(xml.contains("<exclude>com.example.hub.**</exclude>"), xml)
        assertTrue(xml.contains("ServicesResourceTransformer"), xml)
        assertFalse(xml.contains("<artifactSet>"), xml)
        val configuration = xml.substringAfter("</goals>").substringBefore("</execution>").trim()
        assertEquals(relocations, ShadeConfiguration.relocations(configuration))
    }

    @Test
    fun `under the library loader only the listed modules are shaded and nothing is relocated`() {
        val xml = ShadeConfiguration.pluginXml(listOf("studio.sculk:sculk-luckperms"), emptyList(), "com.example.hud")
        assertTrue(xml.contains("<include>studio.sculk:sculk-luckperms</include>"), xml)
        assertFalse(xml.contains("<relocations>"), xml)
    }

    @Test
    fun `relocations are read from a configuration however Maven prints it`() {
        val configuration = """
            <?xml version="1.0" encoding="UTF-8"?>
            <configuration>
              <relocations>
                <relocation><pattern> kotlin </pattern><shadedPattern>a.libs.kotlin</shadedPattern></relocation>
                <relocation><pattern>incomplete</pattern></relocation>
              </relocations>
            </configuration>
        """.trimIndent()
        assertEquals(listOf(Relocation("kotlin", "a.libs.kotlin")), ShadeConfiguration.relocations(configuration))
    }
}
