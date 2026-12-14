package studio.sculk.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** A file holding secrets stays as private as the operator made it: its backups and every rewrite keep its permissions. */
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
