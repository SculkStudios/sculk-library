package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class SiteToken(val token: ConfigSecret = Secret(""))

@Serializable
data class ReceiverSettings(val port: Int = 8192, val sites: Map<String, SiteToken> = mapOf("example" to SiteToken()))

/** A file holding secrets stays as private as the operator made it: its backups and every rewrite keep its permissions. */
@OptIn(SculkExperimental::class)
class ConfigPermissionsTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("receiver.yml")
    private val ownerOnly = PosixFilePermissions.fromString("rw-------")

    @BeforeEach
    fun `posix permissions exist`() {
        assumeTrue("posix" in FileSystems.getDefault().supportedFileAttributeViews(), "the file system has no POSIX permissions")
    }

    private fun permissions(path: Path) = Files.getPosixFilePermissions(path)

    @Test
    fun `a migration backup of an owner-only file is owner-only`() {
        file.writeText("config-version: 1\ntitle: secret\n")
        Files.setPosixFilePermissions(file, ownerOnly)

        SculkConfig.load<MenuSettings>(file) { version = 2 }.getOrThrow()

        val backup = directory.resolve("receiver.yml.v1.bak")
        assertEquals("config-version: 1\ntitle: secret\n", backup.readText())
        assertEquals(ownerOnly, permissions(backup))
        assertEquals(ownerOnly, permissions(file))
    }

    @Test
    fun `the first rewrite of a foreign file keeps it and its backup owner-only`() {
        file.writeText("title: secret\n")
        Files.setPosixFilePermissions(file, ownerOnly)

        SculkConfig.load<MenuSettings>(file) { version = 1 }.getOrThrow()

        assertEquals(ownerOnly, permissions(directory.resolve("receiver.yml.v1.bak")))
        assertEquals(ownerOnly, permissions(file))
    }

    // What this process gives a file it creates without asking for permissions, under its umask.
    private fun defaults() = permissions(Files.createFile(directory.resolve("probe")))

    @Test
    fun `a new file whose type holds a secret anywhere is created owner-only`() {
        SculkConfig.load<ReceiverSettings>(file).getOrThrow()

        assertEquals(ownerOnly, permissions(file))
    }

    @Test
    fun `a new file is created owner-only when the options ask, though its type holds no secret`() {
        SculkConfig.load<MenuSettings>(file) { ownerOnly = true }.getOrThrow()

        assertEquals(ownerOnly, permissions(file))
    }

    @Test
    fun `a new file without secrets takes the permissions any new file gets`() {
        SculkConfig.load<MenuSettings>(file).getOrThrow()

        assertEquals(defaults(), permissions(file))
    }

    @Test
    fun `an existing file keeps its permissions though its type holds a secret`() {
        val shared = PosixFilePermissions.fromString("rw-r-----")
        file.writeText("config-version: 1\nport: 9000\n")
        Files.setPosixFilePermissions(file, shared)

        SculkConfig.load<ReceiverSettings>(file).getOrThrow()

        assertEquals("9000", file.readText().lineSequence().first { it.startsWith("port:") }.substringAfter(": "))
        assertEquals(shared, permissions(file))
    }

    @Test
    fun `a save that recreates a deleted file holding a secret creates it owner-only`() {
        val config = SculkConfig.load<ReceiverSettings>(file).getOrThrow()
        Files.delete(file)

        config.save(config.value.copy(port = 9001)).getOrThrow()

        assertEquals(ownerOnly, permissions(file))
    }

    @Test
    fun `a save keeps the file's own permissions whatever they are`() {
        val config = SculkConfig.load<MenuSettings>(file) { version = 1 }.getOrThrow()
        for (mode in listOf("rw-------", "rw-r-----", "rw-rw-r--")) {
            val wanted = PosixFilePermissions.fromString(mode)
            Files.setPosixFilePermissions(file, wanted)

            config.save(config.value.copy(title = mode)).getOrThrow()

            assertEquals(wanted, permissions(file), mode)
        }
    }
}
