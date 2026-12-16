package studio.sculk.tooling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PaperLoaderSourceTest {
    private val source = PaperLoaderSource.write(
        "com.example.hud.SculkLibraryLoader",
        listOf("studio.sculk:sculk-core:6.0.0", "org.jetbrains.kotlin:kotlin-stdlib:2.4.21"),
        mapOf("codemc" to "https://repo.codemc.io/repository/maven-releases/"),
    )

    @Test
    fun `the loader reaches Central only through Paper's mirror constant`() {
        assertTrue("MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR" in source)
        assertFalse("maven.org" in source)
        assertFalse("maven.apache.org" in source)
    }

    @Test
    fun `a server without the mirror constant is sent to the same mirror, the operator's own first`() {
        val fallback = source.substringAfter("catch (NoSuchFieldError")
        val places = listOf(
            "System.getenv(\"PAPER_DEFAULT_CENTRAL_REPOSITORY\")",
            "System.getProperty(\"org.bukkit.plugin.java.LibraryLoader.centralURL\")",
            "\"https://maven-central.storage-download.googleapis.com/maven2\"",
        ).map(fallback::indexOf)
        assertTrue(places.all { it >= 0 })
        assertEquals(places.sorted(), places)
    }

    @Test
    fun `the loader lists every library and extra repository and lives in the requested package`() {
        assertTrue(source.startsWith("package com.example.hud;"))
        assertTrue("public final class SculkLibraryLoader implements PluginLoader" in source)
        assertTrue("\"studio.sculk:sculk-core:6.0.0\"," in source)
        assertTrue("\"org.jetbrains.kotlin:kotlin-stdlib:2.4.21\"," in source)
        assertTrue("new RemoteRepository.Builder(\"codemc\", \"default\", \"https://repo.codemc.io/repository/maven-releases/\")" in source)
        assertTrue(source.indexOf("\"central\", \"default\", centralMirror()") in 0 until source.indexOf("codemc"))
    }

    @Test
    fun `a plugin that loads Sculk also tries Sculk's own repository, after every other`() {
        val own = "new RemoteRepository.Builder(\"sculk-studio\", \"default\", \"https://repo.sculk.studio\")"
        assertTrue(own in source)
        assertTrue(source.indexOf("codemc") < source.indexOf(own))
    }

    @Test
    fun `Sculk's repository is left out when no library is Sculk's and never added twice`() {
        val without = PaperLoaderSource.write("a.B", listOf("org.jetbrains.kotlin:kotlin-stdlib:2.4.21"))
        assertFalse("repo.sculk.studio" in without)
        val named = PaperLoaderSource.write("a.B", listOf("studio.sculk:sculk-core:6.3.0"), mapOf("sculk" to "https://repo.sculk.studio/"))
        assertEquals(1, Regex("repo\\.sculk\\.studio").findAll(named).count())
    }

    @Test
    fun `a repository the author gave Sculk's id keeps it`() {
        val source =
            PaperLoaderSource.write("a.B", listOf("studio.sculk:sculk-core:6.3.0"), mapOf("sculk-studio" to "https://repo.example.com"))
        assertTrue("Builder(\"sculk-studio\", \"default\", \"https://repo.example.com\")" in source)
        assertTrue("Builder(\"sculk-studio-releases\", \"default\", \"https://repo.sculk.studio\")" in source)
    }

    @Test
    fun `a control character cannot reach the Java source`() {
        assertThrows<IllegalArgumentException> { PaperLoaderSource.write("a.B", listOf("a:b:1\u000a\");"), emptyMap()) }
    }
}
