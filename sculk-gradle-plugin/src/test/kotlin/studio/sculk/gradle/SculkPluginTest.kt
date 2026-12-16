package studio.sculk.gradle

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.tasks.JavaExec
import org.gradle.jvm.tasks.Jar
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.tooling.LoadOrder
import studio.sculk.tooling.Packaging
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.doctor.PluginJar
import studio.sculk.tooling.metrics.BStats

class SculkPluginTest {
    private fun project(): Project = ProjectBuilder.builder().withName("hud").build().also {
        it.version = "1.2.3"
        it.pluginManager.apply("studio.sculk")
    }

    private val Project.sculk: SculkExtension get() = extensions.getByType(SculkExtension::class.java)

    @Test
    fun `release checks search versioned classes and resources only when asked`() {
        val doctor = project().sculk.doctor
        doctor.onlyPackages("shop")
        doctor.forbidStrings("private-endpoint")
        val entries = mapOf("META-INF/versions/25/extra/X.class" to byteArrayOf(), "config.yml" to "private-endpoint".toByteArray())
        val jar = PluginJar.of("shop.jar", entries)
        fun findings() = doctor.pluginChecks("1").flatMap { it.run(jar) }.map { it.checkId }
        assertTrue(findings().isEmpty())
        doctor.includeVersioned.set(true)
        assertEquals(listOf("sculk:unexpected-package"), findings())
        doctor.includeResources.set(true)
        assertEquals(listOf("sculk:forbidden-string", "sculk:unexpected-package"), findings())
    }

    @Test
    fun `applying the plugin registers metadata, loader, Doctor and run tasks`() {
        val project = project()
        listOf("generateSculkMetadata", "generateSculkLoader", "sculkDoctor", "sculkTranslations", "sculkAgentFiles", "shadowJar")
            .plus(listOf("generateSculkMetrics"))
            .plus(listOf("runServer", "runFolia", "runVelocity"))
            .forEach { assertNotNull(project.tasks.findByName(it), it) }
        assertNotNull(project.configurations.findByName("sculkLibrary"))
        assertEquals("plain", (project.tasks.getByName("jar") as Jar).archiveClassifier.get())
        assertTrue(project.tasks.getByName("check").dependsOn.isNotEmpty())
    }

    @Test
    fun `defaults follow the project and the main class`() {
        val project = project()
        val sculk = project.sculk
        sculk.mainClass.set("com.example.hud.HudPlugin")
        assertEquals("hud", sculk.pluginName.get())
        assertEquals("1.2.3", sculk.pluginVersion.get())
        assertEquals(PluginFlavour.BUKKIT, sculk.flavour.get())
        assertEquals(Packaging.LIBRARY_LOADER, sculk.packaging.get())
        assertEquals("1.21.4", sculk.apiVersion.get())
        assertEquals(21, sculk.minimumJava.get())
        assertEquals("com.example.hud.libs", sculk.relocationPrefix.get())
        assertEquals("com.example.hud.SculkLibraryLoader", sculk.loaderClass.get())
        assertEquals(Defaults.sculkVersion, sculk.sculkVersion.get())
    }

    @Test
    fun `bStats reaches implementation only with a service id, as bstats-velocity on a proxy`() {
        val none = project()
        assertTrue(none.configurations.getByName("implementation").dependencies.none { it.group == "org.bstats" })

        val paper = project()
        paper.sculk.mainClass.set("com.example.hud.HudPlugin")
        paper.sculk.metrics { it.bstats(12345) }
        assertEquals("com.example.hud.SculkMetrics", paper.sculk.metrics.metricsClass.get())
        val bukkit = paper.configurations.getByName("implementation").dependencies.single { it.group == "org.bstats" }
        assertEquals("bstats-bukkit" to BStats.VERSION, bukkit.name to bukkit.version)

        val proxy = project()
        proxy.sculk.flavour.set(PluginFlavour.VELOCITY)
        proxy.sculk.metrics { it.bstats(7) }
        val velocity = proxy.configurations.getByName("implementation").dependencies.single { it.group == "org.bstats" }
        assertEquals("bstats-velocity", velocity.name)
    }

    private fun Project.runArguments(task: String): List<String> =
        (tasks.getByName(task) as JavaExec).jvmArgumentProviders.flatMap { it.asArguments() }

    @Test
    fun `every run task turns development checks on unless the build turns them off`() {
        listOf("runServer", "runFolia", "runVelocity").forEach { task ->
            assertTrue("-Dsculk.development=true" in project().runArguments(task), task)
        }
        val off = project().also { project -> project.sculk.dev { it.developmentChecks.set(false) } }
        assertFalse("-Dsculk.development=true" in off.runArguments("runServer"))
    }

    @Test
    fun `hot swap adds enhanced class redefinition to Paper and Folia runs only under the library loader`() {
        val redefinition = "-XX:+AllowEnhancedClassRedefinition"
        assertFalse(redefinition in project().runArguments("runServer"), "off by default")
        val hot = project().also { project -> project.sculk.dev { it.hotswap.set(true) } }
        assertTrue(redefinition in hot.runArguments("runServer"))
        assertTrue(redefinition in hot.runArguments("runFolia"))
        assertFalse(redefinition in hot.runArguments("runVelocity"))
        val shaded = project().also { project ->
            project.sculk.dev { it.hotswap.set(true) }
            project.sculk.packaging.set(Packaging.SHADE)
        }
        assertFalse(redefinition in shaded.runArguments("runServer"), "relocated libraries cannot be hot swapped")
    }

    @Test
    fun `a Velocity plugin shades and needs Java 25`() {
        val sculk = project().sculk
        sculk.flavour.set(PluginFlavour.VELOCITY)
        sculk.pluginName.set("Network Hub")
        assertEquals(Packaging.SHADE, sculk.packaging.get())
        assertEquals(25, sculk.minimumJava.get())
        assertEquals("network-hub", sculk.pluginId.get())
    }

    @Test
    fun `modules and plugin dependencies are recorded by name with Paper's defaults`() {
        val sculk = project().sculk
        sculk.modules("paper", "sculk-config")
        sculk.pluginDependency("LuckPerms") { it.required.set(false) }
        sculk.pluginDependency("Vault")
        assertEquals(setOf("sculk-paper", "sculk-config"), sculk.modules.get())
        val luckPerms = sculk.pluginDependencies.getByName("LuckPerms")
        assertEquals(false, luckPerms.required.get())
        assertEquals(LoadOrder.BEFORE, luckPerms.load.get())
        assertEquals(true, sculk.pluginDependencies.getByName("Vault").required.get())
    }

    @Test
    fun `under the library loader an integration is shaded alone and every module is resolved for the library list`() {
        val plan = ModulePlan.of(PluginFlavour.PAPER, Packaging.LIBRARY_LOADER, setOf("sculk-paper", "sculk-luckperms"))
        assertEquals(listOf("sculk-luckperms" to false), plan.shaded)
        assertEquals(listOf("sculk-paper", "sculk-luckperms"), plan.loaded)
    }

    @Test
    fun `shading and Velocity put every module in the jar with its dependencies`() {
        val shaded = ModulePlan.of(PluginFlavour.BUKKIT, Packaging.SHADE, setOf("sculk-paper"))
        assertEquals(listOf("sculk-paper" to true), shaded.shaded)
        assertTrue(shaded.loaded.isEmpty())
        val velocity = ModulePlan.of(PluginFlavour.VELOCITY, Packaging.LIBRARY_LOADER, setOf("sculk-velocity"))
        assertEquals(listOf("sculk-velocity" to true), velocity.shaded)
    }

    @Test
    fun `on the shared Velocity runtime only modules the runtime does not carry go into the jar`() {
        val plan = ModulePlan.of(PluginFlavour.VELOCITY, Packaging.VELOCITY_RUNTIME, setOf("sculk-velocity", "sculk-luckperms"))
        assertEquals(listOf("sculk-luckperms" to true), plan.shaded)
        assertTrue(plan.loaded.isEmpty())
    }

    @Test
    fun `the shared Velocity runtime packaging is refused for a Paper plugin`() {
        val failure = assertThrows<GradleException> { ModulePlan.of(PluginFlavour.PAPER, Packaging.VELOCITY_RUNTIME, setOf("sculk-paper")) }
        assertTrue(failure.message.orEmpty().contains("VELOCITY_RUNTIME is for Velocity plugins"), failure.message)
    }

    @Test
    fun `an unknown module or one for the other platform fails with every reason`() {
        val failure =
            assertThrows<GradleException> {
                ModulePlan.of(PluginFlavour.BUKKIT, Packaging.LIBRARY_LOADER, setOf("sculk-velocity", "sculk-nope"))
            }
        assertTrue(failure.message.orEmpty().contains("not on Paper"))
        assertTrue(failure.message.orEmpty().contains("sculk-nope"))
    }
}
