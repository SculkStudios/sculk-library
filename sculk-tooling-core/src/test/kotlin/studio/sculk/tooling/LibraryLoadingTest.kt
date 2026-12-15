package studio.sculk.tooling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryLoadingTest {
    private val release = listOf("net.dv8tion:JDA:6.7.0")

    @Test
    fun `released Central coordinates load on both server flavours without findings`() {
        listOf(PluginFlavour.BUKKIT, PluginFlavour.PAPER).forEach { flavour ->
            val findings = LibraryLoading.check(flavour, release, emptyList(), false, BuildTool.GRADLE)
            assertEquals(LibraryFindings(emptyList(), emptyList()), findings)
        }
    }

    @Test
    fun `a library that is not a Maven artifact fails the build and names the fix`() {
        val findings = LibraryLoading.check(PluginFlavour.BUKKIT, release, listOf("project :api"), false, BuildTool.GRADLE)
        assertEquals(1, findings.errors.size)
        assertTrue(findings.errors.single().startsWith("project :api is not a Maven artifact"), findings.errors.single())
        assertTrue(findings.errors.single().contains("from sculkLibrary to implementation"))
    }

    @Test
    fun `extra repositories fail a Bukkit-style plugin, whose libraries come from Central only`() {
        val gradle = LibraryLoading.check(PluginFlavour.BUKKIT, release, emptyList(), true, BuildTool.GRADLE)
        assertTrue(gradle.errors.single().contains("libraryRepository has no effect on a BUKKIT plugin"), gradle.errors.single())
        val maven = LibraryLoading.check(PluginFlavour.BUKKIT, release, emptyList(), true, BuildTool.MAVEN)
        assertTrue(maven.errors.single().contains("<libraryRepositories>"), maven.errors.single())
        assertTrue(LibraryLoading.check(PluginFlavour.PAPER, release, emptyList(), true, BuildTool.GRADLE).errors.isEmpty())
    }

    @Test
    fun `snapshots warn unless a Paper loader has its own repositories to find them in`() {
        val snapshots = listOf("studio.sculk:sculk-core:6.0.0-SNAPSHOT", "com.example:lib:1.0-20261208.101010-3")
        assertEquals(2, LibraryLoading.check(PluginFlavour.BUKKIT, snapshots, emptyList(), false, BuildTool.GRADLE).warnings.size)
        assertEquals(2, LibraryLoading.check(PluginFlavour.PAPER, snapshots, emptyList(), false, BuildTool.GRADLE).warnings.size)
        assertTrue(LibraryLoading.check(PluginFlavour.PAPER, snapshots, emptyList(), true, BuildTool.GRADLE).warnings.isEmpty())
    }

    @Test
    fun `Velocity has no library loader to check`() {
        val findings = LibraryLoading.check(PluginFlavour.VELOCITY, release, listOf("project :api"), true, BuildTool.GRADLE)
        assertTrue(findings.errors.isEmpty() && findings.warnings.isEmpty())
    }

    @Test
    fun `only snapshot versions count as snapshots`() {
        assertTrue(LibraryLoading.isSnapshot("a:b:1.0-SNAPSHOT"))
        assertTrue(LibraryLoading.isSnapshot("a:b:jar:linux:1.0-SNAPSHOT"))
        assertFalse(LibraryLoading.isSnapshot("a:b:1.0"))
        assertFalse(LibraryLoading.isSnapshot("a:b"))
    }
}
