package studio.sculk.doctor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.Secret
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.Severity
import studio.sculk.doctor.testing.FakeFactSource
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeRuntime
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

class SupportBundleTest {
    @TempDir
    lateinit var folder: Path

    private val runtime = FakeRuntime().also { it.start() }

    private val leaky = object : DoctorCheck<RuntimeFacts> {
        override val id = "SD198"
        override val name = "leaky"
        override val summary = "Quotes a secret."
        override fun run(facts: RuntimeFacts): List<Finding> =
            listOf(Finding("SD198", Severity.WARNING, "login as admin with hunter2-pass failed", "Check the password."))
    }

    private fun doctor() = Doctor(runtime, FakeFactSource(FakeFactSource.healthyPaper()), folder, checks = listOf(leaky))

    private fun read(zip: Path): Map<String, String> = ZipFile(zip.toFile()).use { file ->
        file.entries().asSequence().associate { entry -> entry.name to file.getInputStream(entry).readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    fun `a bundle holds the report, the live state, the named files and the extras, every one masked`() {
        val config = Files.writeString(
            folder.resolve("config.yml"),
            "database:\n  password: hunter2-pass\n  host: db.example\n",
        )
        val redactor = Redactor.default.withSecret(Secret("hunter2-pass"))

        val zip = runtime.executor.run {
            doctor().supportBundle(listOf(config), mapOf("versions.txt" to "votifier 2.7 token=abc123"), redactor)
        }.getOrThrow()

        assertEquals(folder.resolve("support"), zip.parent)
        assertTrue(zip.fileName.toString().matches(Regex("""support-\d{8}-\d{6}\.zip""")), zip.toString())
        val entries = read(zip)
        assertEquals(
            listOf("doctor.txt", "doctor.json", "live.txt", "files/config.yml", "versions.txt", "bundle.txt"),
            entries.keys.toList(),
        )
        entries.forEach { (name, text) -> assertFalse("hunter2-pass" in text || "abc123" in text, "$name: $text") }
        assertEquals("database:\n  password: <redacted>\n  host: db.example\n", entries["files/config.yml"])
        assertTrue("login as admin with <redacted> failed" in entries.getValue("doctor.txt"))
        assertTrue("SD198" in entries.getValue("doctor.json"))
        assertTrue("files/config.yml\n" in entries.getValue("bundle.txt"))
    }

    @Test
    fun `a file that cannot be read is listed in the bundle instead of failing it`() {
        val missing = folder.resolve("gone.yml")
        val subfolder = Files.createDirectories(folder.resolve("logs"))

        val zip = runtime.executor.run { doctor().supportBundle(listOf(missing, subfolder)) }.getOrThrow()

        val manifest = read(zip).getValue("bundle.txt")
        assertTrue("not included: $missing (no such file)" in manifest, manifest)
        assertTrue("not included: $subfolder (a folder; name its files)" in manifest, manifest)
    }

    @Test
    fun `a file larger than the limit keeps its end, where a log's latest lines are`() {
        val log = folder.resolve("latest.log")
        Files.newBufferedWriter(log).use { writer ->
            writer.write("FIRST LINE\n")
            repeat(Doctor.MAX_FILE_BYTES / 16) { writer.write("filler line #15\n") }
            writer.write("LAST LINE\n")
        }

        val zip = runtime.executor.run { doctor().supportBundle(listOf(log)) }.getOrThrow()

        val text = read(zip).getValue("files/latest.log")
        assertEquals(Doctor.MAX_FILE_BYTES, text.length)
        assertTrue(text.endsWith("LAST LINE\n"))
        assertFalse("FIRST LINE" in text)
        assertTrue("files/latest.log holds the last ${Doctor.MAX_FILE_BYTES} of its" in read(zip).getValue("bundle.txt"))
    }

    @Test
    fun `two bundles never replace each other, and an extra cannot leave the bundle or take its own entries' names`() {
        val doctor = doctor()

        val first = runtime.executor.run { doctor.supportBundle() }.getOrThrow()
        val second = runtime.executor.run { doctor.supportBundle() }.getOrThrow()

        assertNotEquals(first, second)
        assertTrue(Files.exists(first) && Files.exists(second))
        listOf("../escape.txt", "/etc/passwd", "doctor.txt", "files/x.yml", " ").forEach { name ->
            assertThrows<IllegalArgumentException> { runtime.executor.run { doctor.supportBundle(extras = mapOf(name to "x")) } }
        }
    }
}
