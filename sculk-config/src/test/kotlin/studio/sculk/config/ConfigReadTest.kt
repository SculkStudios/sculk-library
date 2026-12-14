package studio.sculk.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@OptIn(SculkExperimental::class)
class ConfigReadTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("config.yml")

    @Test
    fun `a foreign file reads as plain values in file order with text as written and is never touched`() {
        val written = """
            # An older plugin's file
            storage:
              type: mysql
              use-ssl: true
              port: 3306
              ratio: 0.5
              password: ${'$'}{DB_PASSWORD}
            sites:
            - 'PlanetMC;https://example.com'
            - ''
            empty:
            nothing: null
        """.trimIndent() + "\n"
        file.writeText(written)
        val modified = Files.getLastModifiedTime(file)

        val values = SculkConfig.read(file).getOrThrow()

        assertEquals(
            mapOf(
                "storage" to mapOf("type" to "mysql", "use-ssl" to true, "port" to 3306L, "ratio" to 0.5, "password" to "\${DB_PASSWORD}"),
                "sites" to listOf("PlanetMC;https://example.com", ""),
                "empty" to null,
                "nothing" to null,
            ),
            values,
        )
        assertEquals(listOf("storage", "sites", "empty", "nothing"), values.keys.toList())
        assertEquals(written, file.readText())
        assertEquals(modified, Files.getLastModifiedTime(file))
    }

    @Test
    fun `text that is not YAML is invalid config and a missing file is an operation that failed`() {
        file.writeText("key: [unclosed\n")

        assertInstanceOf(InvalidConfig::class.java, SculkConfig.read(file))
        assertInstanceOf(SculkFailure.OperationFailed::class.java, SculkConfig.read(directory.resolve("absent.yml")))
    }

    @Test
    fun `a file whose top level is a list is invalid config`() {
        file.writeText("- a\n- b\n")

        assertInstanceOf(InvalidConfig::class.java, SculkConfig.read(file))
    }
}
