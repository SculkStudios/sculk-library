package studio.sculk.tooling.doctor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.tooling.BuildTool
import studio.sculk.tooling.Packaging
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.PluginLayout
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BuildChecksTest {
    private fun jar(vararg entries: String, major: Int = 65, services: Map<String, List<String>> = emptyMap()) =
        JarFacts("plugin.jar", entries.toSet(), major, entries.filter { it.endsWith(".class") }.take(1), services)

    private fun coordinates(text: String) = requireNotNull(Coordinates.parseOrNull(text))

    private val stdlib = LoadedLibrary(coordinates("org.jetbrains.kotlin:kotlin-stdlib:2.4.21"), jar("kotlin/Unit.class"))
    private val core = LoadedLibrary(coordinates("studio.sculk:sculk-core:6.0.0"), jar("studio/sculk/Sculk.class"))

    private val healthy = BuildFacts(
        flavour = PluginFlavour.PAPER,
        packaging = Packaging.LIBRARY_LOADER,
        apiVersion = "1.21.4",
        compiledPaperApi = "1.21.4-R0.1-SNAPSHOT",
        minimumJava = 21,
        pluginJar = jar("com/example/Hud.class", "paper-plugin.yml"),
        libraries = listOf(stdlib, core),
        shaded = emptyList(),
        sculkModules = listOf(core.coordinates),
        relocations = emptyList(),
    )

    private fun ids(facts: BuildFacts) = BuildChecks.run(facts).findings.map { it.checkId to it.severity }

    @Test
    fun `a library-loaded Paper plugin with matching metadata passes every check`() {
        val report = BuildChecks.run(healthy)
        assertTrue(report.findings.isEmpty(), report.toText())
        assertEquals(7, BuildChecks.catalogue().map { it.id }.distinct().size)
    }

    @Test
    fun `classes newer than the servers' Java are an error, in the jar and in loaded libraries`() {
        assertEquals(listOf("SD001" to Severity.ERROR), ids(healthy.copy(pluginJar = jar("com/example/Hud.class", major = 69))))
        val newLibrary = core.copy(jar = jar("studio/sculk/Sculk.class", major = 69))
        assertEquals(listOf("SD001" to Severity.ERROR), ids(healthy.copy(libraries = listOf(stdlib, newLibrary))))
        assertTrue(ids(healthy.copy(pluginJar = jar("a/B.class", major = 69), minimumJava = 25)).isEmpty())
    }

    @Test
    fun `a Kotlin standard library both shaded and loaded is an error`() {
        val findings = ids(healthy.copy(pluginJar = jar("kotlin/Unit.class", "com/example/Hud.class")))
        assertEquals(listOf("SD002" to Severity.ERROR), findings)
    }

    @Test
    fun `a Kotlin standard library shaded under two packages is an error`() {
        val twice = healthy.copy(libraries = listOf(core), pluginJar = jar("a/libs/kotlin/Unit.class", "b/libs/kotlin/Unit.class"))
        assertEquals(listOf("SD002" to Severity.ERROR), ids(twice))
    }

    @Test
    fun `an unrelocated Kotlin in a Bukkit-style plugin is a warning`() {
        val bukkit = healthy.copy(
            flavour = PluginFlavour.BUKKIT,
            packaging = Packaging.SHADE,
            libraries = emptyList(),
            shaded = listOf(core.coordinates),
            pluginJar = jar("kotlin/Unit.class"),
        )
        assertEquals(listOf("SD002" to Severity.WARNING), ids(bukkit))
    }

    @Test
    fun `a Sculk module the plugin compiles against but nothing loads is an error`() {
        val config = coordinates("studio.sculk:sculk-config:6.0.0")
        val findings = BuildChecks.run(healthy.copy(sculkModules = listOf(core.coordinates, config))).findings
        assertEquals(listOf("SD003"), findings.map { it.checkId })
        assertTrue(findings.single().message.contains("sculk-config"))
        assertTrue(findings.single().fix.contains("sculk { modules(\"config\") }"), findings.single().fix)
    }

    @Test
    fun `the code generation annotations are compiled against and need nothing at run time`() {
        val annotations = coordinates("studio.sculk:sculk-codegen-annotations:6.1.0")
        assertTrue(ids(healthy.copy(sculkModules = listOf(core.coordinates, annotations))).isEmpty())
    }

    @Test
    fun `a finding in a Maven build names the Maven setting that fixes it`() {
        val config = coordinates("studio.sculk:sculk-config:6.0.0")
        val facts = healthy.copy(sculkModules = listOf(core.coordinates, config), apiVersion = null, tool = BuildTool.MAVEN)
        val fixes = BuildChecks.run(facts).findings.associate { it.checkId to it.fix }
        assertEquals(setOf("SD003", "SD006"), fixes.keys)
        assertTrue(fixes.getValue("SD003").contains("compile scope instead of provided"), fixes.toString())
        assertTrue(fixes.getValue("SD006").contains("<apiVersion>1.21.4</apiVersion>"), fixes.toString())
        assertFalse(fixes.values.any { "sculk {" in it }, fixes.toString())
    }

    @Test
    fun `a component both shaded and loaded and an integration in the loader list are errors`() {
        val luckperms = LoadedLibrary(coordinates("studio.sculk:sculk-luckperms:6.0.0"), jar())
        val facts = healthy.copy(shaded = listOf(core.coordinates), libraries = listOf(stdlib, core, luckperms))
        assertEquals(listOf("SD003" to Severity.ERROR, "SD003" to Severity.ERROR), ids(facts))
    }

    @Test
    fun `colliding, chained and reserved relocations are errors`() {
        fun relocated(vararg pairs: Pair<String, String>) = ids(
            healthy.copy(
                packaging = Packaging.SHADE,
                libraries = emptyList(),
                shaded = listOf(core.coordinates),
                relocations = pairs.map {
                    Relocation(it.first, it.second)
                },
            ),
        )
        assertEquals(listOf("SD004" to Severity.ERROR), relocated("kotlin" to "a.kotlin", "kotlinx" to "a.kotlin"))
        assertEquals(listOf("SD004" to Severity.ERROR), relocated("kotlin" to "com.example.kotlin", "com.example" to "x.example"))
        assertEquals(listOf("SD004" to Severity.ERROR), relocated("kotlin" to "studio.sculk.kotlin"))
        assertTrue(relocated("kotlin" to "com.example.libs.kotlin", "kotlinx" to "com.example.libs.kotlinx").isEmpty())
    }

    @Test
    fun `a service file still naming a relocated class is an error`() {
        val services = mapOf("javax.script.ScriptEngineFactory" to listOf("kotlin.script.Engine"))
        val facts = healthy.copy(
            packaging = Packaging.SHADE,
            libraries = emptyList(),
            shaded = listOf(core.coordinates),
            relocations = listOf(Relocation("kotlin", "com.example.libs.kotlin")),
            pluginJar = jar("com/example/libs/kotlin/script/Engine.class", services = services),
        )
        assertEquals(listOf("SD004" to Severity.ERROR), ids(facts))
    }

    @Test
    fun `shading a GPL or plugin-provided API is an error found by coordinates or by package`() {
        val byCoordinates = healthy.copy(shaded = listOf(coordinates("com.github.retrooper:packetevents-spigot:2.14.0")))
        assertEquals(listOf("SD005" to Severity.ERROR), ids(byCoordinates))
        val byPackage = healthy.copy(pluginJar = jar("net/luckperms/api/LuckPerms.class"))
        val finding = BuildChecks.run(byPackage).findings.single()
        assertEquals("SD005", finding.checkId)
        assertTrue(finding.message.contains("LuckPerms"))
        assertTrue(ids(healthy.copy(shaded = listOf(coordinates("me.lucko:commodore:2.2")))).isEmpty())
    }

    @Test
    fun `a missing, malformed, too old or too new api-version is reported and Velocity has none`() {
        assertEquals(listOf("SD006" to Severity.ERROR), ids(healthy.copy(apiVersion = null)))
        assertEquals(listOf("SD006" to Severity.ERROR), ids(healthy.copy(apiVersion = "1.21.x")))
        assertEquals(listOf("SD006" to Severity.WARNING), ids(healthy.copy(apiVersion = "1.20")))
        assertEquals(listOf("SD006" to Severity.WARNING), ids(healthy.copy(apiVersion = "26.3", minimumJava = 25)))
        assertTrue(ids(healthy.copy(apiVersion = "26.3", compiledPaperApi = "26.3.build.273-stable", minimumJava = 25)).isEmpty())
        val velocity = healthy.copy(
            flavour = PluginFlavour.VELOCITY,
            apiVersion = null,
            packaging = Packaging.SHADE,
            libraries = emptyList(),
            shaded = listOf(core.coordinates),
        )
        assertTrue(ids(velocity).isEmpty())
    }

    @Test
    fun `the JSON report counts errors and names every check`() {
        val report = BuildChecks.run(healthy.copy(apiVersion = null))
        val json = Json.parseToJsonElement(report.toJson()).jsonObject
        assertEquals(1, json["errors"]?.jsonPrimitive?.int)
        assertTrue(report.toText().contains("SD006 api-version"))
        assertTrue(report.hasErrors)
        assertFalse(BuildChecks.run(healthy).hasErrors)
    }

    @Test
    fun `scanning a jar reads class versions and service files`(@TempDir directory: File) {
        val file = directory.resolve("plugin.jar")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("a/B.class"))
            zip.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, 0, 69))
            zip.putNextEntry(ZipEntry("META-INF/versions/99/a/C.class"))
            zip.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, 0, 99))
            zip.putNextEntry(ZipEntry("META-INF/services/a.Service"))
            zip.write("# comment\na.Impl\n".toByteArray())
        }
        val facts = JarFacts.scan(file)
        assertEquals(69, facts.maxClassMajor)
        assertEquals(listOf("a/B.class"), facts.newestClasses)
        assertEquals(mapOf("a.Service" to listOf("a.Impl")), facts.services)
    }

    private val shared = BuildFacts(
        flavour = PluginFlavour.VELOCITY,
        packaging = Packaging.VELOCITY_RUNTIME,
        apiVersion = null,
        compiledPaperApi = null,
        minimumJava = 25,
        pluginJar = jar("com/example/Lobby.class", "velocity-plugin.json", PluginLayout.VELOCITY_RUNTIME_REQUIREMENT),
        libraries = emptyList(),
        shaded = emptyList(),
        sculkModules = listOf("sculk-velocity-runtime", "sculk-velocity", "sculk-core").map { coordinates("studio.sculk:$it:6.1.0") },
        relocations = emptyList(),
    )

    @Test
    fun `a Velocity plugin on the shared runtime leaves the runtime's modules out and passes`() {
        val report = BuildChecks.run(shared)
        assertTrue(report.findings.isEmpty(), report.toText())
    }

    @Test
    fun `a plugin on the shared runtime that carries Kotlin or a runtime module is an error`() {
        val withKotlin = shared.copy(pluginJar = jar("kotlin/Unit.class", PluginLayout.VELOCITY_RUNTIME_REQUIREMENT))
        assertTrue(("SD009" to Severity.ERROR) in ids(withKotlin), ids(withKotlin).toString())
        val withCore = shared.copy(pluginJar = jar("META-INF/sculk/sculk-core.properties", PluginLayout.VELOCITY_RUNTIME_REQUIREMENT))
        assertEquals(listOf("SD009" to Severity.ERROR), ids(withCore))
        val shadedCore = shared.copy(shaded = listOf(coordinates("studio.sculk:sculk-core:6.1.0")))
        assertEquals(listOf("SD009" to Severity.ERROR), ids(shadedCore))
    }

    @Test
    fun `a plugin on the shared runtime that does not name its Sculk version is a warning`() {
        assertEquals(listOf("SD009" to Severity.WARNING), ids(shared.copy(pluginJar = jar("com/example/Lobby.class"))))
    }

    @Test
    fun `a module the runtime does not carry must still reach the proxy`() {
        val integration = shared.copy(sculkModules = shared.sculkModules + coordinates("studio.sculk:sculk-luckperms:6.1.0"))
        assertEquals(listOf("SD003" to Severity.ERROR), ids(integration))
        val shadedIntegration = integration.copy(shaded = listOf(coordinates("studio.sculk:sculk-luckperms:6.1.0")))
        assertTrue(ids(shadedIntegration).isEmpty(), ids(shadedIntegration).toString())
    }

    @Test
    fun `the shared runtime packaging on a Paper plugin is an error`() {
        assertEquals(listOf("SD009" to Severity.ERROR), ids(healthy.copy(packaging = Packaging.VELOCITY_RUNTIME)))
    }
}
