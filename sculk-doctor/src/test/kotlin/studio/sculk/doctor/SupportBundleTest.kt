package studio.sculk.doctor

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.Secret
import studio.sculk.config.SculkConfig
import studio.sculk.config.SecretValue
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.Severity
import studio.sculk.doctor.testing.FakeFactSource
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeRuntime
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.zip.ZipFile

@Serializable
private data class Receiver(
    val port: Int = 8192,
    @SecretValue val privateKey: String = "",
    @SecretValue val phrase: String = "",
    val host: String = "a",
)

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
    fun `no line of a multi-line secret in a file Sculk saved, or an operator pasted, reaches a bundle`() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded)
        val pem = "-----BEGIN PRIVATE KEY-----\n$body\n-----END PRIVATE KEY-----\n"
        val phrase = "correct horse\n\nit's a \"battery\"\n  staple: indented"
        val written = folder.resolve("receiver.yml")
        val config = SculkConfig.load<Receiver>(written).getOrThrow()
        config.save(Receiver(privateKey = pem, phrase = phrase, host = "kept.example")).getOrThrow()
        assertEquals(pem, config.reload().getOrThrow().privateKey)
        // Quoted text may continue at any indentation, as when a key is pasted between two quotes.
        val pasted = folder.resolve("pasted.yml")
        Files.writeString(pasted, "port: 1\nphrase: \"correct horse\nstaple: here\"\nprivate-key: \"$pem\"\nhost: kept.example\n")
        assertEquals("kept.example", SculkConfig.load<Receiver>(pasted).getOrThrow().value.host)
        val secretPaths = config.fields().filter { it.secret }.map { it.path }

        val zip = runtime.executor.run {
            doctor().supportBundle(listOf(written, pasted), redact = Redactor.default.withSecretPaths(secretPaths))
        }.getOrThrow()

        val entries = read(zip)
        val lines = (pem.lines() + phrase.lines() + "staple: here").map { it.trim() }.filter { it.isNotEmpty() }
        for (name in listOf("files/receiver.yml", "files/pasted.yml")) {
            val text = entries.getValue(name)
            lines.forEach { assertFalse(it in text, "$name holds '$it': $text") }
            assertTrue("private-key: <redacted>" in text && "host: kept.example" in text, text)
        }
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
        assertTrue(text.length in Doctor.MAX_FILE_BYTES - 16..Doctor.MAX_FILE_BYTES, "${text.length}")
        assertTrue(text.startsWith("filler line #15\n"), "a line that was cut open is left out")
        assertTrue(text.endsWith("LAST LINE\n"))
        assertFalse("FIRST LINE" in text)
        assertTrue("files/latest.log holds the last ${Doctor.MAX_FILE_BYTES} of its" in read(zip).getValue("bundle.txt"))
    }

    @Test
    fun `a secret that the size limit cuts open leaves nothing behind`() {
        val key = List(20) { "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC7${'a' + it}+/=" }
        val end = key.joinToString("\n", postfix = "\n-----END PRIVATE KEY-----\nLAST LINE\n")
        val log = folder.resolve("latest.log")
        val filler = "filler line #15\n".repeat((Doctor.MAX_FILE_BYTES - end.length) / 16)
        Files.writeString(log, "-----BEGIN PRIVATE KEY-----\n$end$filler")

        val zip = runtime.executor.run { doctor().supportBundle(listOf(log)) }.getOrThrow()

        val text = read(zip).getValue("files/latest.log")
        assertTrue(text.startsWith("LAST LINE\nfiller"), text.take(200))
    }

    @Test
    fun `a file in UTF-16, as older PowerShell writes it, is read and masked`() {
        val file = folder.resolve("notes.txt")
        Files.write(file, "\uFEFFpassword=hunter2 é\n".toByteArray(Charsets.UTF_16LE))

        val zip = runtime.executor.run { doctor().supportBundle(listOf(file)) }.getOrThrow()

        assertEquals("password=<redacted> é\n", read(zip).getValue("files/notes.txt"))
    }

    @Test
    fun `a UTF-16 file larger than the limit is still read as one`() {
        for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val file = folder.resolve("large-$charset.txt")
            val text = "\uFEFF" + "filler line #15\n".repeat(Doctor.MAX_FILE_BYTES / 32) + "password=hunter2 end\n"
            Files.write(file, text.toByteArray(charset))

            val zip = runtime.executor.run { doctor().supportBundle(listOf(file)) }.getOrThrow()

            val read = read(zip).getValue("files/large-$charset.txt")
            assertTrue(read.startsWith("filler line #15\n") && read.endsWith("password=<redacted> end\n"), read.takeLast(80))
        }
    }

    @Test
    fun `the whole value of a secret in a properties file is masked, and a backup of a YAML file is read as YAML`() {
        val zip = runtime.executor.run {
            doctor().supportBundle(
                extras = mapOf(
                    "server.properties" to "motd=A password server\nrcon.password=hunter two\n",
                    "config.yml.v1.bak" to "tokens:\n  a: hunter\nport: 1\n",
                ),
            )
        }.getOrThrow()

        val entries = read(zip)
        assertEquals("motd=A password server\nrcon.password=<redacted>\n", entries["server.properties"])
        assertEquals("tokens: <redacted>\nport: 1\n", entries["config.yml.v1.bak"])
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
