@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Plain values written as YAML read back as the same values, the counterpart of SculkConfig.read. */
class ConfigWriteTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("sites.yml")

    @Test
    fun `plain values are written in order under a header and read back as the same values`() {
        val values = linkedMapOf(
            "sites" to linkedMapOf(
                "planet" to linkedMapOf("url" to "https://example.com", "weight" to 3, "ratio" to 0.5, "enabled" to true),
            ),
            "aliases" to listOf("pmc", ""),
            "nothing" to null,
            "words" to listOf("no", "null", "123", "yes"),
        )

        SculkConfig.write(file, values, header = listOf("Sites imported from 2.x.")).getOrThrow()

        assertEquals(
            """
            |# Sites imported from 2.x.
            |
            |sites:
            |  planet:
            |    url: https://example.com
            |    weight: 3
            |    ratio: 0.5
            |    enabled: true
            |aliases:
            |  - pmc
            |  - ''
            |nothing: null
            |words:
            |  - 'no'
            |  - 'null'
            |  - '123'
            |  - 'yes'
            |
            """.trimMargin(),
            file.readText(),
        )
        val read = SculkConfig.read(file).getOrThrow()
        assertEquals(
            mapOf("planet" to mapOf("url" to "https://example.com", "weight" to 3L, "ratio" to 0.5, "enabled" to true)),
            read["sites"],
        )
        assertEquals(listOf("pmc", ""), read["aliases"])
        assertEquals(listOf("no", "null", "123", "yes"), read["words"])
    }

    @Test
    fun `text is literal by default, so a placeholder in a value is never read from the environment`() {
        SculkConfig.write(file, mapOf("password" to "\${DB_PASSWORD}")).getOrThrow()

        assertEquals("password: $\${DB_PASSWORD}\n", file.readText())
    }

    @Test
    fun `file text keeps a placeholder, so writing what read returns copies the values`() {
        val source = directory.resolve("old.yml")
        source.writeText("storage:\n  password: \${DB_PASSWORD}\n  port: 3306\n")

        SculkConfig.write(file, SculkConfig.read(source).getOrThrow(), fileText = true).getOrThrow()

        assertEquals(SculkConfig.read(source).getOrThrow(), SculkConfig.read(file).getOrThrow())
        assertFalse("$\${" in file.readText(), file.readText())
    }

    @Test
    fun `a value a section cannot hold is a programming error and writes nothing`() {
        assertThrows<IllegalArgumentException> { SculkConfig.write(file, mapOf("when" to Any())) }

        assertEquals(false, file.exists())
    }

    @Test
    fun `a file that cannot be written fails as an operation, not an exception`() {
        val blocked = directory.resolve("taken")
        blocked.writeText("a file, not a folder")

        val failure = SculkConfig.write(blocked.resolve("sites.yml"), mapOf("a" to 1))

        assertInstanceOf(SculkFailure.OperationFailed::class.java, failure)
    }

    @Test
    fun `an owner-only file is created readable by its owner alone`() {
        assumeTrue("posix" in FileSystems.getDefault().supportedFileAttributeViews(), "the file system has no POSIX permissions")

        SculkConfig.write(file, mapOf("token" to "secret"), ownerOnly = true).getOrThrow()

        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file))
    }
}
