package studio.sculk.tooling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.tooling.doctor.BuildChecks
import studio.sculk.tooling.doctor.BuildFacts
import studio.sculk.tooling.doctor.JarFacts
import studio.sculk.tooling.obfuscate.Obfuscation
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class IntegrationUpstreamsTest {
    private val floodgate = "# provided\nupstream=org.geysermc.floodgate, org.geysermc.cumulus\n"

    private fun jar(file: File, vararg entries: Pair<String, String>): File {
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { (name, text) ->
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `a module's file names its upstream packages and a malformed one is refused`() {
        assertEquals(listOf("org.geysermc.floodgate", "org.geysermc.cumulus"), IntegrationUpstreams.parse(floodgate))
        assertEquals(emptyList<String>(), IntegrationUpstreams.parse("# nothing\n"))
        assertThrows<IllegalArgumentException> { IntegrationUpstreams.parse("upstream=org/geysermc/") }
        val packages = IntegrationUpstreams.parse(floodgate)
        val rules = listOf("-dontwarn org.geysermc.cumulus.**", "-dontwarn org.geysermc.floodgate.**")
        assertEquals(rules, IntegrationUpstreams.dontWarn(packages))
        assertEquals(listOf("org/geysermc/cumulus/", "org/geysermc/floodgate/"), IntegrationUpstreams.paths(packages))
    }

    @Test
    fun `every integration file a jar carries is read, keyed by module, and nothing else is`(@TempDir directory: File) {
        val file = jar(
            directory.resolve("plugin.jar"),
            "META-INF/sculk/integrations/sculk-floodgate.properties" to floodgate,
            "META-INF/sculk/integrations/sculk-vault.properties" to "upstream=net.milkbowl.vault",
            "META-INF/sculk/integrations/nested/other.properties" to "upstream=com.example",
            "plugin.yml" to "name: Shop",
        )
        assertEquals(
            mapOf(
                "sculk-floodgate" to listOf("org.geysermc.floodgate", "org.geysermc.cumulus"),
                "sculk-vault" to listOf("net.milkbowl.vault"),
            ),
            IntegrationUpstreams.read(file),
        )
        assertEquals(IntegrationUpstreams.read(file), JarFacts.scan(file).upstreams)
        assertEquals(emptyMap<String, List<String>>(), IntegrationUpstreams.read(directory.resolve("missing.jar")))
    }

    @Test
    fun `ProGuard is told not to warn about the packages shaded integration modules link against`(@TempDir directory: File) {
        val text = Obfuscation.configuration(
            program = directory.resolve("program.jar"),
            output = directory.resolve("renamed.jar"),
            libraries = emptyList(),
            mapping = directory.resolve("mapping.txt"),
            entryPoints = emptyList(),
            probe = null,
            keeps = emptyList(),
            rules = listOf("-keepnames class com.example.Named"),
            ruleFiles = emptyList(),
            upstreams = listOf("org.geysermc.floodgate", "org.geysermc.floodgate"),
        )
        val lines = text.lines()
        assertEquals(1, lines.count { it == "-dontwarn org.geysermc.floodgate.**" }, text)
        assertTrue(lines.indexOf("-dontwarn org.geysermc.floodgate.**") < lines.indexOf("-keepnames class com.example.Named"), text)
    }

    @Test
    fun `the Doctor refuses a jar that carries a package a shaded integration module declares as provided`() {
        val upstreams = mapOf("sculk-example" to listOf("com.example.upstream"))
        fun facts(vararg entries: String) = BuildFacts(
            flavour = PluginFlavour.PAPER,
            packaging = Packaging.SHADE,
            apiVersion = "1.21.4",
            compiledPaperApi = "1.21.4-R0.1-SNAPSHOT",
            minimumJava = 21,
            pluginJar = JarFacts("plugin.jar", entries.toSet() + "paper-plugin.yml", 65, emptyList(), emptyMap(), upstreams),
            libraries = emptyList(),
            shaded = emptyList(),
            sculkModules = emptyList(),
            relocations = emptyList(),
        )
        val clean = BuildChecks.shadedProvidedApi.run(facts("com/example/Shop.class"))
        assertEquals(emptyList<Any>(), clean)
        val finding = BuildChecks.shadedProvidedApi.run(facts("com/example/Shop.class", "com/example/upstream/Api.class")).single()
        assertEquals("SD005", finding.checkId)
        assertTrue(finding.message.contains("sculk-example") && finding.message.contains("com/example/upstream"), finding.message)
    }

    @Test
    fun `every Sculk module that loads an integration declares the packages it links against`() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { it.resolve("settings.gradle.kts").isFile }
        val loaders = root.listFiles().orEmpty().filter { it.name.startsWith("sculk-") && it.name !in TOOLING }.filter { module ->
            module.resolve("src/main/kotlin").walkTopDown().any { it.extension == "kt" && "IntegrationLoader.load(" in it.readText() }
        }
        assertTrue(loaders.isNotEmpty())
        loaders.forEach { module ->
            val file = module.resolve("src/main/resources/${IntegrationUpstreams.DIRECTORY}${module.name}.properties")
            assertTrue(file.isFile, "${module.name} loads an integration but has no $file")
            assertTrue(IntegrationUpstreams.parse(file.readText()).isNotEmpty(), "$file names no upstream package")
        }
    }

    private companion object {
        // They name IntegrationLoader in a string, to find the adapters other modules load.
        val TOOLING = setOf("sculk-tooling-core", "sculk-gradle-plugin", "sculk-maven-plugin")
    }
}
