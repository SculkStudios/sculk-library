package studio.sculk.tooling.init

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow

class ProjectGeneratorTest {
    private val versions = GeneratorVersions("6.0.0", "2.4.21", "1.21.4-R0.1-SNAPSHOT", "4.3.1", "6.1.3", "1.0.0")

    private fun generate(options: ProjectOptions) = ProjectGenerator.generate(options, versions).getOrThrow().files

    @Test
    fun `a Paper project is one build with a paper-plugin yml, the platform modules, a tested command and CI`() {
        val files = generate(ProjectOptions("Hello", "com.example"))
        assertEquals(
            setOf(
                "settings.gradle.kts", "gradle.properties", ".gitignore", "README.md", "AGENTS.md", "CLAUDE.md",
                ".cursor/rules/sculk.mdc", ".github/workflows/build.yml",
                "build.gradle.kts", "src/main/kotlin/com/example/hello/HelloPlugin.kt", "src/main/kotlin/com/example/hello/Commands.kt",
                "src/test/kotlin/com/example/hello/CommandsTest.kt",
            ),
            files.keys,
        )
        val build = files.getValue("build.gradle.kts")
        assertTrue(build.contains("id(\"studio.sculk\") version \"6.0.0\""), build)
        assertTrue(build.contains("flavour = PluginFlavour.PAPER"), build)
        assertTrue(build.contains("mainClass = \"com.example.hello.HelloPlugin\""), build)
        assertTrue(build.contains("foliaSupported = false"), build)
        assertTrue(build.contains("modules(\"paper\", \"commands-paper\")"), build)
        assertTrue(build.contains("testImplementation(\"studio.sculk:sculk-testkit\")"), build)
        assertTrue(files.getValue("src/main/kotlin/com/example/hello/HelloPlugin.kt").startsWith("package com.example.hello\n"))
        assertFalse(files.values.any { it.contains("{{") }, "every placeholder and condition is rendered")
    }

    @Test
    fun `a release reads Sculk from Central or a given mirror and a snapshot from the local Maven repository`() {
        val release = generate(ProjectOptions("Hello", "com.example")).getValue("settings.gradle.kts")
        assertFalse(release.contains("mavenLocal"), release)
        assertFalse(release.contains("exclusiveContent"), release)
        val pluginManagement = release.substringBefore("plugins {")
        assertTrue(pluginManagement.indexOf("mavenCentral()") in 0 until pluginManagement.indexOf("gradlePluginPortal()"), release)
        val mirror = ProjectGenerator.generate(ProjectOptions("Hello", "com.example"), versions, sculkRepository = "file:/tmp/repo/")
            .getOrThrow().files.getValue("settings.gradle.kts")
        assertEquals(2, Regex("""forRepository \{ maven\("file:/tmp/repo/"\) }""").findAll(mirror).count(), mirror)
        val hostile = ProjectGenerator.generate(ProjectOptions("Hello", "com.example"), versions, sculkRepository = "x\") }; evil(\"")
        assertTrue(hostile is SculkFailure, hostile.toString())
        val snapshot = ProjectGenerator.generate(ProjectOptions("Hello", "com.example"), versions.copy(sculk = "6.0.0-SNAPSHOT"))
            .getOrThrow().files.getValue("settings.gradle.kts")
        assertTrue(snapshot.contains("forRepository { mavenLocal() }"), snapshot)
        assertTrue(snapshot.contains("includeGroupAndSubgroups(\"studio.sculk\")"), snapshot)
    }

    @Test
    fun `a Folia project declares folia-supported and plugin yml is chosen by the metadata option`() {
        val build = generate(ProjectOptions("Hello", "com.example", ProjectPlatform.FOLIA, PaperMetadata.PLUGIN_YML))
            .getValue("build.gradle.kts")
        assertTrue(build.contains("foliaSupported = true"), build)
        assertTrue(build.contains("flavour = PluginFlavour.BUKKIT"), build)
    }

    @Test
    fun `a Velocity project uses the Velocity modules on Java 25`() {
        val files = generate(ProjectOptions("HubPlugin", "net.example", ProjectPlatform.VELOCITY, modules = setOf("config")))
        val build = files.getValue("build.gradle.kts")
        assertTrue(build.contains("flavour = PluginFlavour.VELOCITY"), build)
        assertTrue(build.contains("modules(\"velocity\", \"commands-velocity\", \"config\")"), build)
        assertTrue(build.contains("jvmToolchain(25)"), build)
        assertTrue("src/main/kotlin/net/example/hubplugin/HubPlugin.kt" in files.keys, files.keys.toString())
    }

    @Test
    fun `a network project puts each extra module on the side it runs on`() {
        val files = generate(ProjectOptions("Net", "com.example", ProjectPlatform.NETWORK, modules = setOf("config", "inventory")))
        assertTrue(files.getValue("settings.gradle.kts").contains("include(\"paper\", \"velocity\")"))
        assertTrue(files.getValue("build.gradle.kts").contains("apply false"))
        val paper = files.getValue("paper/build.gradle.kts")
        val velocity = files.getValue("velocity/build.gradle.kts")
        assertTrue(paper.contains("modules(\"paper\", \"commands-paper\", \"config\", \"inventory\")"), paper)
        assertTrue(velocity.contains("modules(\"velocity\", \"commands-velocity\", \"config\")"), velocity)
        assertFalse(paper.contains(" version \""), "versions come from the root build")
        assertTrue("paper/src/main/kotlin/com/example/net/paper/NetPlugin.kt" in files.keys)
        assertTrue("velocity/src/test/kotlin/com/example/net/velocity/CommandsTest.kt" in files.keys)
    }

    @Test
    fun `tests and CI are left out when not asked for`() {
        val files = generate(ProjectOptions("Hello", "com.example", tests = false, ci = false))
        assertFalse(files.keys.any { it.startsWith(".github/") || it.startsWith("src/test/") }, files.keys.toString())
        assertFalse(files.getValue("build.gradle.kts").contains("junit"))
    }

    @Test
    fun `names, packages and modules that would not build are refused with the option at fault`() {
        fun failure(options: ProjectOptions) = ProjectGenerator.generate(options, versions).failureOrNull() as SculkFailure.InvalidInput
        assertEquals("--name", failure(ProjectOptions("1Hello", "com.example")).location)
        assertEquals("--name", failure(ProjectOptions("Hello World", "com.example")).location)
        assertEquals("--group", failure(ProjectOptions("Hello", "com.Example")).location)
        assertEquals("--package", failure(ProjectOptions("Hello", "com.example", packageName = "com.example.object")).location)
        val velocityOnPaper = failure(ProjectOptions("Hello", "com.example", modules = setOf("commands-velocity")))
        assertEquals("--modules", velocityOnPaper.location)
        assertTrue(velocityOnPaper.received.contains("runs on a Velocity proxy"), velocityOnPaper.received)
        assertEquals("--modules", failure(ProjectOptions("Hello", "com.example", modules = setOf("nonexistent"))).location)
        assertEquals("--modules", failure(ProjectOptions("Hello", "com.example", modules = setOf("testkit"))).location)
    }

    @Test
    fun `the bundled versions are the ones this build pins`() {
        val bundled = GeneratorVersions.bundled()
        assertTrue(bundled.sculk.isNotBlank() && bundled.kotlin.isNotBlank() && bundled.paperApi.startsWith("1.21.4"), bundled.toString())
    }

    @Test
    fun `a condition hides its lines and an unknown placeholder is a template bug`() {
        val template = "a\n{{#if on}}\nb {{x}}\n{{/if}}\n{{#unless on}}\nc\n{{/unless}}"
        assertEquals("a\nb 1", Templates.render(template, mapOf("x" to "1"), mapOf("on" to true)))
        assertEquals("a\nc", Templates.render(template, mapOf("x" to "1"), mapOf("on" to false)))
        val error = runCatching { Templates.render("{{missing}}", emptyMap(), emptyMap()) }.exceptionOrNull()
        assertTrue(error is IllegalStateException, error.toString())
    }

    @Test
    fun `a new project tells coding assistants which Sculk it uses inside a block Sculk owns`() {
        val files = generate(ProjectOptions("Hello", "com.example"))
        val agents = files.getValue("AGENTS.md")
        assertTrue(agents.startsWith("# Hello\n"), agents)
        assertTrue(agents.contains("${AgentFiles.BEGIN}\n"), agents)
        assertTrue(agents.contains("## Sculk Studio 6.0.0\n"), agents)
        assertTrue(agents.trimEnd().endsWith(AgentFiles.END), agents)
        assertEquals("@AGENTS.md\n", files.getValue("CLAUDE.md"))
        assertTrue(files.getValue(".cursor/rules/sculk.mdc").startsWith("---\ndescription: "))
    }

    @Test
    fun `refreshing the agent block rewrites only what lies between the markers`() {
        val old = "# Mine\n\nKeep this.\n\n${AgentFiles.rules("6.0.0")}\n\nAnd this.\n"
        val refreshed = AgentFiles.refresh(old, "6.1.0")
        assertEquals(old.replace(AgentFiles.rules("6.0.0"), AgentFiles.rules("6.1.0")), refreshed)
        assertEquals(refreshed, AgentFiles.refresh(refreshed, "6.1.0"), "refreshing twice changes nothing")
    }

    @Test
    fun `an AGENTS file without the block gets it appended, and a broken pair of markers is left alone`() {
        assertEquals("# Mine\n\n${AgentFiles.rules("6.0.0")}\n", AgentFiles.refresh("# Mine\n", "6.0.0"))
        assertTrue(AgentFiles.refresh(null, "6.0.0").orEmpty().contains(AgentFiles.BEGIN))
        assertEquals(null, AgentFiles.refresh("# Mine\n${AgentFiles.END}\n", "6.0.0"))
        assertEquals(null, AgentFiles.refresh("# Mine\n${AgentFiles.BEGIN}\n", "6.0.0"))
    }
}
