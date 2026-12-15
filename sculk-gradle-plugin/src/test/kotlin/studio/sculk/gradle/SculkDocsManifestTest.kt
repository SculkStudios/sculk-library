package studio.sculk.gradle

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.docs.DocsManifest
import java.io.File

/** What a plugin's manifest function returns; loaded by the runner in a class loader of its own. */
@OptIn(SculkExperimental::class)
object ExampleDocs {
    fun manifest(): DocsManifest = DocsManifest.build { placeholder("%hud_level%", "3", "int", "The player's level.") }
}

object NotADocsManifest {
    fun manifest(): String = "not a manifest"
}

@OptIn(SculkExperimental::class)
class SculkDocsManifestTest {
    @TempDir
    lateinit var directory: File

    private fun classpathList(): File = directory.resolve("classpath.txt").apply {
        val entries = listOf(ExampleDocs::class.java, DocsManifest::class.java, Unit::class.java)
            .map { File(it.protectionDomain.codeSource.location.toURI()).absolutePath }.distinct()
        writeText(entries.joinToString("\n"))
    }

    private fun <T> isolated(block: () -> T): T {
        val previous = Thread.currentThread().contextClassLoader
        return try {
            block()
        } finally {
            Thread.currentThread().contextClassLoader = previous
        }
    }

    @Test
    fun `the runner writes the json the manifest function's manifest gives, with the build's name, version and source`() {
        val output = directory.resolve("docs-manifest.json")
        val status = isolated { DocsManifestRunner.run(classpathList(), ExampleDocs::class.java.name, "hud", "1.2.3", "abc1234", output) }
        assertEquals(0, status)
        val json = output.readText()
        assertTrue("\"plugin\": \"hud\"" in json && "\"source\": \"abc1234\"" in json && "%hud_level%" in json, json)
    }

    @Test
    fun `a missing class or a function returning something else is reported rather than written`() {
        val output = directory.resolve("docs-manifest.json")
        assertEquals(
            DocsManifestRunner.MISSING,
            isolated { DocsManifestRunner.run(classpathList(), "nope.Docs", "hud", "1", null, output) },
        )
        assertEquals(
            DocsManifestRunner.MISSING,
            isolated { DocsManifestRunner.run(classpathList(), NotADocsManifest::class.java.name, "hud", "1", null, output) },
        )
        assertFalse(output.exists())
    }

    @Test
    fun `the task is registered with the plugin's id and version and writes under build sculk`() {
        val project = ProjectBuilder.builder().withName("hud").build().also {
            it.version = "1.2.3"
            it.pluginManager.apply("studio.sculk")
        }
        project.extensions.getByType(SculkExtension::class.java).docsManifest("studio.hud.Docs")
        val task = project.tasks.getByName("sculkDocsManifest") as SculkDocsManifest
        assertEquals("studio.hud.Docs", task.manifestClass.get())
        assertEquals("hud", task.pluginName.get())
        assertEquals("1.2.3", task.pluginVersion.get())
        assertTrue(task.manifest.get().asFile.invariantSeparatorsPath.endsWith("build/sculk/docs-manifest.json"))
    }
}
