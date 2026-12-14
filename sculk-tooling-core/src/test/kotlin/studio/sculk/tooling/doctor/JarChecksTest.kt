package studio.sculk.tooling.doctor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JarChecksTest {
    private fun bytesOf(type: Class<*>): ByteArray =
        checkNotNull(type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")).use { it.readBytes() }

    private val jar = PluginJar.of(
        "shop.jar",
        mapOf(
            "studio/sculk/tooling/doctor/Licensed.class" to bytesOf(Licensed::class.java),
            "com/example/shop/libs/bstats/Metrics.class" to bytesOf(Licensed::class.java),
            "com/vexsoftware/votifier/Vote.class" to ByteArray(0),
            "paper-plugin.yml" to "name: Shop\nversion: 1.0\nmain: com.example.Shop\n".toByteArray(),
        ),
    )

    @Test
    fun `a forbidden package is found as a package or as a path`() {
        val findings = JarChecks.forbiddenPackages(listOf("com.vexsoftware", "com/nexomc/")).run(jar)
        assertEquals(1, findings.size, findings.toString())
        assertEquals("sculk:forbidden-package", findings.single().checkId)
        assertEquals(Severity.ERROR, findings.single().severity)
    }

    @Test
    fun `required strings are found in constant pools and missing ones are reported`() {
        assertTrue(JarChecks.requiredStrings(listOf("%%__USER__%%")).run(jar).isEmpty())
        val missing = JarChecks.requiredStrings(listOf("%%__NONCE__%%")).run(jar)
        assertEquals(listOf("No class holds the string '%%__NONCE__%%'."), missing.map { it.message })
        assertEquals(2, JarChecks.forbiddenStrings(listOf("__USER__")).run(jar).single().message.split(", ").size)
    }

    @Test
    fun `a relocation needs its target present and its original absent`() {
        assertTrue(JarChecks.relocated(mapOf("org.bstats" to "com.example.shop.libs.bstats")).run(jar).isEmpty())
        val findings = JarChecks.relocated(mapOf("com.vexsoftware" to "com.example.shop.libs.votifier")).run(jar)
        assertEquals(2, findings.size, findings.toString())
    }

    @Test
    fun `classes newer than the limit are reported`() {
        assertTrue(JarChecks.maxClassVersion(65).run(jar).isEmpty())
        assertEquals(1, JarChecks.maxClassVersion(61).run(jar).size)
    }

    @Test
    fun `the metadata version must be the build's`() {
        assertTrue(JarChecks.metadataVersion("1.0").run(jar).isEmpty())
        assertEquals(1, JarChecks.metadataVersion("1.1").run(jar).size)
    }

    @Test
    fun `a custom check's messages become findings and a throw becomes one error`() {
        val custom = PluginJarCheck("shop:no-votifier", Severity.WARNING, "Use compileOnly.") { jar ->
            jar.classNames.filter { it.startsWith("com.vexsoftware.") }.map { "Shades $it." }
        }
        val findings = custom.run(jar)
        assertEquals(
            listOf(Finding("shop:no-votifier", Severity.WARNING, "Shades com.vexsoftware.votifier.Vote.", "Use compileOnly.")),
            findings,
        )
        assertEquals("no-votifier", custom.name)
        val broken = PluginJarCheck("shop:broken", Severity.WARNING, "-") { error("boom") }.run(jar)
        assertEquals(Severity.ERROR, broken.single().severity)
        assertTrue(broken.single().message.contains("boom"))
    }

    @Test
    fun `custom ids must be namespaced and stay out of the sculk namespace`() {
        assertNull(JarChecks.idProblem("daisyvotes:receiver-port"))
        assertNotNull(JarChecks.idProblem("receiver-port"))
        assertNotNull(JarChecks.idProblem("Daisy:Port"))
        assertNotNull(JarChecks.idProblem("sculk:mine"))
    }
}
