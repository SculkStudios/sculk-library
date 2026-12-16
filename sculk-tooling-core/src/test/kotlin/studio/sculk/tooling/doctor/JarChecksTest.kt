package studio.sculk.tooling.doctor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
    fun `module descriptors are checked for bytecode and strings but do not add an unnamed package`() {
        val descriptor = bytesOf(Licensed::class.java)
        val jar = PluginJar.of("modules.jar", mapOf("META-INF/versions/21/module-info.class" to descriptor))
        assertTrue(JarChecks.onlyPackages(listOf("shop"), includeVersioned = true).run(jar).isEmpty())
        assertEquals(1, JarChecks.maxClassVersion(61, includeVersioned = true).run(jar).size)
        assertEquals(1, JarChecks.forbiddenStrings(listOf("__USER__"), includeVersioned = true).run(jar).size)
    }

    @Test
    fun `a kept name must retain both its base class and each original override`(@TempDir directory: File) {
        val base = "shop/Hook.class"
        val override = "META-INF/versions/25/$base"
        val entries = listOf(base, override).associateWith { classFile("shop/Hook", "java/lang/Object") }
        val original = File(directory, "original.jar")
        ZipOutputStream(original.outputStream()).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        for (name in listOf("shop.Hook", "shop.*")) {
            val check = JarChecks.keptNames(listOf(name), includeVersioned = true)
            assertTrue(check.run(PluginJar.of("complete.jar", entries), original).isEmpty())
            for (missing in entries.keys) {
                val finished = PluginJar.of("stripped.jar", entries - missing)
                val finding = check.run(finished, original).single()
                assertEquals("Missing kept class file $missing.", finding.message)
            }
            assertTrue(JarChecks.keptNames(listOf(name)).run(PluginJar.of("base.jar", entries - override), original).isEmpty())
        }
    }

    @Test
    fun `an event override keeps its own handler list and inherits through the nearest versioned parent`() {
        val event = "shop/BuyEvent"
        val parent = "shop/Parent"
        val jar = PluginJar.of(
            "events.jar",
            mapOf(
                "$event.class" to classFile(event, "org/bukkit/event/Event", handlers = true),
                "META-INF/versions/17/$parent.class" to classFile(parent, "org/bukkit/event/Event", abstract = true),
                "META-INF/versions/21/$event.class" to classFile(event, parent),
            ),
        )
        val names = listOf("shop.BuyEvent")
        assertTrue(JarChecks.keptNames(names).run(jar).isEmpty())
        val finding = JarChecks.keptNames(names, includeVersioned = true).run(jar).single()
        assertTrue("META-INF/versions/21/$event.class" in finding.message)
    }

    @Test
    fun `strict checks inspect each version separately and resources only when selected`() {
        val versioned = "META-INF/versions/25/other/Plugin.class"
        val release = PluginJar.of(
            "multi.jar",
            mapOf(
                "other/Plugin.class" to classFile("other/Plugin", "java/lang/Object"),
                versioned to bytesOf(Licensed::class.java).apply { this[7] = 69 },
                "META-INF/versions/25/hidden/Check.class" to classFile("hidden/Check", "java/lang/Object"),
                "config.yml" to "url: private-endpoint".toByteArray(),
            ),
        )
        assertTrue(JarChecks.maxClassVersion(65).run(release).isEmpty())
        assertTrue(JarChecks.onlyPackages(listOf("other")).run(release).isEmpty())
        assertTrue(JarChecks.forbiddenStrings(listOf("__USER__", "private-endpoint")).run(release).isEmpty())
        assertEquals(1, JarChecks.maxClassVersion(65, includeVersioned = true).run(release).size)
        assertEquals(1, JarChecks.onlyPackages(listOf("other"), includeVersioned = true).run(release).size)
        assertEquals(1, JarChecks.renamed(listOf("hidden"), includeVersioned = true).run(release).size)
        assertEquals(1, JarChecks.forbiddenPackages(listOf("hidden"), includeVersioned = true).run(release).size)
        val relocation = mapOf("hidden" to "other")
        assertTrue(JarChecks.relocated(relocation).run(release).isEmpty())
        assertEquals(1, JarChecks.relocated(relocation, includeVersioned = true).run(release).size)
        val strings = listOf("__USER__", "private-endpoint")
        val failures = JarChecks.forbiddenStrings(strings, includeVersioned = true, includeResources = true).run(release)
        assertEquals(2, failures.size)
        assertTrue(failures.any { versioned in it.message })
        assertTrue(failures.any { "config.yml" in it.message })
        assertTrue(JarChecks.requiredStrings(strings, includeVersioned = true, includeResources = true).run(release).isEmpty())
    }

    @Test
    fun `metadata finds a v prefix and snapshot suffix without matching a longer version`() {
        val check = JarChecks.metadataVersionNot(listOf("2.9.0"))
        fun findings(text: String) = check.run(PluginJar.of("shop.jar", mapOf("plugin.yml" to "description: $text".toByteArray())))
        for (text in listOf("v2.9.0", "2.9.0-SNAPSHOT", "V2.9.0-rc.1")) assertEquals(1, findings(text).size, text)
        for (text in listOf("12.9.0", "2.9.0.1", "v2.9.01", "rev2.9.0")) assertTrue(findings(text).isEmpty(), text)
    }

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

    // A class file as a compiler would write it, with a static getHandlerList() when [handlers] is set.
    private fun classFile(name: String, superName: String, handlers: Boolean = false, abstract: Boolean = false): ByteArray {
        val writer = ClassWriter(0)
        val access = Opcodes.ACC_PUBLIC or (if (abstract) Opcodes.ACC_ABSTRACT else 0)
        writer.visit(Opcodes.V21, access, name, null, superName, null)
        if (handlers) {
            writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "getHandlerList", "()Lorg/bukkit/event/HandlerList;", null, null)
                .visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private val released = PluginJar.of(
        "shop-2.0.jar",
        mapOf(
            "com/example/shop/Shop.class" to classFile("com/example/shop/Shop", "java/lang/Object"),
            "com/example/shop/api/ShopEvent.class" to
                classFile("com/example/shop/api/ShopEvent", "org/bukkit/event/Event", abstract = true),
            "com/example/shop/api/BuyEvent.class" to
                classFile("com/example/shop/api/BuyEvent", "com/example/shop/api/ShopEvent", handlers = true),
            "com/example/shop/api/SellEvent.class" to classFile("com/example/shop/api/SellEvent", "com/example/shop/api/ShopEvent"),
            "com/example/shop/a/b.class" to classFile("com/example/shop/a/b", "java/lang/Object"),
            "com/example/shop/licence/Check.class" to classFile("com/example/shop/licence/Check", "java/lang/Object"),
            "org/slf4j/Logger.class" to classFile("org/slf4j/Logger", "java/lang/Object"),
            "paper-plugin.yml" to "name: Shop\nversion: 2.0\nmain: com.example.shop.Shop\n".toByteArray(),
            "plugin.yml" to "name: Shop\nversion: 1.9\nmain: com.example.shop.Shop\ndescription: Shop, since 1.9.1\n".toByteArray(),
        ),
    )

    @Test
    fun `every metadata file must declare the build's version, so a stale plugin yml beside paper-plugin yml is found`() {
        assertEquals(
            listOf("plugin.yml declares version 1.9, but the build is version 2.0."),
            JarChecks.metadataVersion("2.0").run(released).map { it.message },
        )
    }

    @Test
    fun `a previous version named anywhere in the metadata is found, but not inside a longer version`() {
        assertEquals(
            listOf("plugin.yml still names 1.9, a version released before this build."),
            JarChecks.metadataVersionNot(listOf("1.9", "1.8")).run(released).map { it.message },
        )
        assertEquals("sculk:stale-metadata-version", JarChecks.metadataVersionNot(listOf("1.9")).run(released).single().checkId)
        assertTrue(JarChecks.metadataVersionNot(listOf("1")).run(jar).isEmpty())
    }

    @Test
    fun `kept names must survive under their names and an event must keep its static getHandlerList`() {
        assertTrue(JarChecks.keptNames(listOf("com.example.shop.Shop", "com/example/shop/api/BuyEvent")).run(released).isEmpty())
        assertEquals(
            listOf(
                "No class lies under com.example.gone under its name.",
                "com.example.shop.Missing is not in the jar under its name.",
                "com.example.shop.api.SellEvent is a Bukkit event without a static getHandlerList(), so no listener can register for it.",
            ),
            JarChecks.keptNames(listOf("com.example.shop.api.*", "com.example.shop.Missing", "com.example.gone.*")).run(released)
                .map { it.message },
        )
    }

    @Test
    fun `a package obfuscation should have renamed must be empty`() {
        assertTrue(JarChecks.renamed(listOf("com.example.shop.internal")).run(released).isEmpty())
        assertEquals(
            listOf("1 classes are still under com.example.shop.licence, such as com.example.shop.licence.Check."),
            JarChecks.renamed(listOf("com/example/shop/licence/")).run(released).map { it.message },
        )
    }

    @Test
    fun `only the allowed packages may hold classes`() {
        assertTrue(JarChecks.onlyPackages(listOf("com.example.shop", "org.slf4j")).run(released).isEmpty())
        assertEquals(
            listOf("1 classes lie outside the allowed packages, in org.slf4j, such as org.slf4j.Logger."),
            JarChecks.onlyPackages(listOf("com.example.shop")).run(released).map { it.message },
        )
    }

    @Test
    fun `custom ids must be namespaced and stay out of the sculk namespace`() {
        assertNull(JarChecks.idProblem("daisyvotes:receiver-port"))
        assertNotNull(JarChecks.idProblem("receiver-port"))
        assertNotNull(JarChecks.idProblem("Daisy:Port"))
        assertNotNull(JarChecks.idProblem("sculk:mine"))
    }
}
