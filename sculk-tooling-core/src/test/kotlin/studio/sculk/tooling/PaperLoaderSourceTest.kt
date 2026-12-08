package studio.sculk.tooling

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
    fun `the loader lists every library and extra repository and lives in the requested package`() {
        assertTrue(source.startsWith("package com.example.hud;"))
        assertTrue("public final class SculkLibraryLoader implements PluginLoader" in source)
        assertTrue("\"studio.sculk:sculk-core:6.0.0\"," in source)
        assertTrue("\"org.jetbrains.kotlin:kotlin-stdlib:2.4.21\"," in source)
        assertTrue("new RemoteRepository.Builder(\"codemc\", \"default\", \"https://repo.codemc.io/repository/maven-releases/\")" in source)
        assertTrue(source.indexOf("MAVEN_CENTRAL_DEFAULT_MIRROR") < source.indexOf("codemc"))
    }

    @Test
    fun `a control character cannot reach the Java source`() {
        assertThrows<IllegalArgumentException> { PaperLoaderSource.write("a.B", listOf("a:b:1\u000a\");"), emptyMap()) }
    }
}
