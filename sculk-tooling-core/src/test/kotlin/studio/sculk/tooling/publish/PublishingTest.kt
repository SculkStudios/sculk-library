package studio.sculk.tooling.publish

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.tooling.pack.JsonReader
import java.nio.file.Files
import java.nio.file.Path

class PublishingTest {
    @TempDir
    lateinit var dir: Path

    private val release =
        Release("1.2.0", "Example 1.2.0", "Fixes \"quotes\"\nand lines", ReleaseChannel.BETA, listOf("1.21.4", "26.3"), Path.of("x.jar"))

    @Test
    fun `Modrinth metadata names the file part, the loaders and the version type`() {
        val json = JsonReader.parse(
            Publishing.modrinthMetadata(release, ModrinthTarget("api", "abc", listOf("paper", "folia"), true)),
        ) as Map<*, *>
        assertEquals("1.2.0", json["version_number"])
        assertEquals("beta", json["version_type"])
        assertEquals(listOf("paper", "folia"), json["loaders"])
        assertEquals(listOf("1.21.4", "26.3"), json["game_versions"])
        assertEquals(listOf("file"), json["file_parts"])
        assertEquals("file", json["primary_file"])
        assertEquals("Fixes \"quotes\"\nand lines", json["changelog"])
        assertEquals(true, json["featured"])
    }

    @Test
    fun `Hangar metadata keys the platform versions and the one file by platform`() {
        val json = JsonReader.parse(
            Publishing.hangarMetadata(release, HangarTarget("api", "Example", "PAPER", listOf("1.21.4"), "Beta")),
        ) as Map<*, *>
        assertEquals(mapOf("PAPER" to listOf("1.21.4")), json["platformDependencies"])
        assertEquals(listOf(mapOf("platforms" to listOf("PAPER"))), json["files"])
        assertEquals("Beta", json["channel"])
    }

    @Test
    fun `the claimed game versions are the tested anchors from the plugin's api version up`() {
        val all = Publishing.gameVersions("1.21.4")
        assertEquals("1.21.4", all.first())
        assertTrue(Publishing.gameVersions("26.1").none { it.startsWith("1.") }, Publishing.gameVersions("26.1").toString())
    }

    @Test
    fun `a token is found in any file that holds it and a blank token in none`() {
        val properties = dir.resolve("gradle.properties").also { Files.writeString(it, "modrinth.token=mrp_abc\n") }
        val build = dir.resolve("build.gradle.kts").also { Files.writeString(it, "plugins {}\n") }
        assertEquals(listOf(properties), Publishing.filesHolding("mrp_abc", listOf(properties, build, dir.resolve("missing"))))
        assertEquals(emptyList<Path>(), Publishing.filesHolding(" ", listOf(properties)))
    }
}
