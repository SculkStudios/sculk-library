package studio.sculk.doctor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RuntimeScanTest {
    @TempDir
    lateinit var folder: Path

    private fun jar(name: String, vararg entries: Pair<String, String>): Path {
        val path = folder.resolve(name)
        ZipOutputStream(Files.newOutputStream(path)).use { zip ->
            entries.forEach { (entry, content) ->
                zip.putNextEntry(ZipEntry(entry))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return path
    }

    @Test
    fun `a jar with unrelocated Sculk and Kotlin exposes both, a relocated one exposes neither`() {
        val open = jar(
            "open.jar",
            "studio/sculk/SculkResult.class" to "",
            "META-INF/sculk/sculk-core.properties" to "module=sculk-core\nversion=6.0.0\n",
            "kotlin/KotlinVersion.class" to "",
            "plugin.yml" to "name: Open\n",
        )
        assertEquals("6.0.0" to InstalledPlugin.UNKNOWN, RuntimeScan.exposedRuntimes(RuntimeScan.contents(open), emptyList()))
        val relocated = jar(
            "relocated.jar",
            "my/libs/studio/sculk/SculkResult.class" to "",
            "META-INF/sculk/sculk-core.properties" to "module=sculk-core\nversion=6.0.0\n",
            "my/libs/kotlin/KotlinVersion.class" to "",
        )
        assertEquals(null to null, RuntimeScan.exposedRuntimes(RuntimeScan.contents(relocated), emptyList()))
    }

    @Test
    fun `libraries the server loads win over shaded copies and carry their versions`() {
        val libraries = listOf("org.jetbrains.kotlin:kotlin-stdlib:2.4.21", "studio.sculk:sculk-core:6.1.0")
        assertEquals("6.1.0" to "2.4.21", RuntimeScan.exposedRuntimes(RuntimeScan.contents(null), libraries))
    }

    @Test
    fun `metadata gives the name, folia support and libraries`() {
        val yaml = "name: 'Shop'\nversion: 1\nfolia-supported: true # yes\n" +
            "libraries:\n  - org.example:lib:1.0\n  - \"org.example:other:2.0\"\nmain: a.B\n"
        assertEquals("Shop", RuntimeScan.declaredName(yaml))
        assertTrue(RuntimeScan.foliaSupported(yaml))
        assertEquals(listOf("org.example:lib:1.0", "org.example:other:2.0"), RuntimeScan.declaredLibraries(yaml))
        assertFalse(RuntimeScan.foliaSupported("name: X\nfolia-supported: false\n"))
        assertEquals("proxyplugin", RuntimeScan.declaredName("""{"id": "proxyplugin", "name": "Proxy Plugin"}"""))
    }

    @Test
    fun `jars whose plugin is not loaded are listed, loaded ones and non-jars are not`() {
        jar("Loaded.jar", "plugin.yml" to "name: Loaded\n")
        jar("Broken.jar", "plugin.yml" to "name: Broken\nlibraries:\n  - org.example:lib:1.0\n")
        jar("NoMetadata.jar", "a.txt" to "")
        Files.writeString(folder.resolve("notes.txt"), "not a jar")
        val unloaded = RuntimeScan.unloadedPlugins(folder, listOf("loaded"))
        assertEquals(listOf(UnloadedPlugin("Broken.jar", "Broken", 1), UnloadedPlugin("NoMetadata.jar", null, 0)), unloaded)
        assertEquals(emptyList<UnloadedPlugin>(), RuntimeScan.unloadedPlugins(folder.resolve("missing"), emptyList()))
    }

    @Test
    fun `modules are read from their markers in every loader, once per version`() {
        val first = jar(
            "a.jar",
            "META-INF/sculk/sculk-core.properties" to "version=6.0.0\n",
            "META-INF/sculk/sculk-text.properties" to "version=6.0.0\n",
        )
        val second = jar("b.jar", "META-INF/sculk/sculk-text.properties" to "version=6.1.0\n")
        URLClassLoader(arrayOf(first.toUri().toURL(), second.toUri().toURL()), null).use { loader ->
            val modules = RuntimeScan.visibleModules(listOf(loader, loader), listOf("sculk-core", "sculk-text", "sculk-paper"))
            assertEquals(
                listOf(ModuleCopy("sculk-core", "6.0.0"), ModuleCopy("sculk-text", "6.0.0"), ModuleCopy("sculk-text", "6.1.0")),
                modules,
            )
        }
    }

    @Test
    fun `log lines about the plugin and deprecated or legacy API are found, its own lines and Doctor output are not`() {
        val log = folder.resolve("latest.log")
        Files.writeString(
            log,
            """
            [12:00:00 WARN]: Legacy plugin Shop v1.0 does not specify an api-version.
            [12:00:00 WARN]: Plugin ShopExtra uses deprecated API
            [12:00:01 INFO]: [Shop] Enabling Shop v1.0 with deprecated config
            [12:00:02 WARN]: Shop is using experimental API: io.papermc.paper.Example
            [12:00:03 ERROR]:   ERROR   SD102 server-version: Shop declares api-version 26.4
            [12:00:04 INFO]: Shop loaded
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                "[12:00:00 WARN]: Legacy plugin Shop v1.0 does not specify an api-version.",
                "[12:00:02 WARN]: Shop is using experimental API: io.papermc.paper.Example",
            ),
            RuntimeScan.loggedWarnings(log, "Shop"),
        )
        assertEquals(emptyList<String>(), RuntimeScan.loggedWarnings(folder.resolve("none.log"), "Shop"))
    }

    @Test
    fun `the class-file Java of a loaded class is read from its bytes`() {
        assertEquals(21, RuntimeScan.classFileJava(RuntimeScan::class.java))
        assertNull(RuntimeScan.jarOf(String::class.java))
    }
}
