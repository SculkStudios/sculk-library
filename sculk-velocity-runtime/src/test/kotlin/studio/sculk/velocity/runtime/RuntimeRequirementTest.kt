package studio.sculk.velocity.runtime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.outputStream
import kotlin.io.path.writeText

class RuntimeRequirementTest {
    private fun problem(required: String, provided: String): String =
        RuntimeRequirement.problem("lobby", required, provided) ?: throw AssertionError("$required on $provided was accepted")

    @Test
    fun `a runtime at the required version or newer within the major serves the plugin`() {
        assertNull(RuntimeRequirement.problem("lobby", "6.1.0", "6.1.0"))
        assertNull(RuntimeRequirement.problem("lobby", "6.1.0", "6.1.3"))
        assertNull(RuntimeRequirement.problem("lobby", "6.0.4", "6.2.0"))
        assertNull(RuntimeRequirement.problem("lobby", "6.1.0-SNAPSHOT", "6.1.0"))
    }

    @Test
    fun `a runtime older than the plugin's Sculk names both versions and the update`() {
        val message = problem("6.2.0", "6.1.4")
        assertTrue("lobby needs Sculk 6.2.0 or newer" in message, message)
        assertTrue("6.1.4" in message, message)
        assertTrue("Update sculk-velocity-runtime" in message, message)
        problem("6.1.1", "6.1.0")
    }

    @Test
    fun `another major version is refused in either direction`() {
        assertTrue("one major version" in problem("7.0.0", "6.9.0"))
        assertTrue("one major version" in problem("6.0.0", "7.0.0"))
    }

    @Test
    fun `a version that is not major dot minor is not judged`() {
        assertNull(RuntimeRequirement.problem("lobby", "dev", "6.1.0"))
        assertNull(RuntimeRequirement.problem("lobby", "6.1.0", "unknown"))
    }

    @Test
    fun `the requirement is read from the entry the Gradle plugin writes`(@TempDir directory: Path) {
        val jar = directory.resolve("lobby.jar")
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(RuntimeRequirement.ENTRY))
            zip.write("sculk=6.1.0\n".toByteArray())
            zip.closeEntry()
        }
        assertEquals("6.1.0", RuntimeRequirement.read(jar))
    }

    @Test
    fun `a jar without the entry, or no jar at all, states no requirement`(@TempDir directory: Path) {
        val jar = directory.resolve("plain.jar")
        ZipOutputStream(jar.outputStream()).use { zip -> zip.putNextEntry(ZipEntry("plugin.yml")) }
        assertNull(RuntimeRequirement.read(jar))
        val notAJar = directory.resolve("broken.jar").apply { writeText("not a zip") }
        assertNull(RuntimeRequirement.read(notAJar))
        assertNull(RuntimeRequirement.read(directory.resolve("missing.jar")))
    }
}
