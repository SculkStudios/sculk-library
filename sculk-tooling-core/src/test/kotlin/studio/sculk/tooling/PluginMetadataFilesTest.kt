package studio.sculk.tooling

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

class PluginMetadataFilesTest {
    private fun yaml(text: String): Map<*, *> = Load(LoadSettings.builder().build()).loadFromString(text) as Map<*, *>

    private val bukkit = PluginMetadata(
        flavour = PluginFlavour.BUKKIT,
        name = "Hud",
        version = "1.0.0",
        main = "com.example.hud.HudPlugin",
        apiVersion = "1.21.4",
        authors = listOf("Daisy"),
        foliaSupported = true,
        dependencies = listOf(
            PluginDependency("LuckPerms", required = true, load = LoadOrder.BEFORE),
            PluginDependency("PlaceholderAPI", required = false, load = LoadOrder.BEFORE),
            PluginDependency("Late", required = false, load = LoadOrder.AFTER),
        ),
        libraries = listOf("studio.sculk:sculk-core:6.0.0", "org.jetbrains.kotlin:kotlin-stdlib:2.4.21"),
    )

    @Test
    fun `a Bukkit-style plugin maps dependencies onto depend, softdepend and loadbefore`() {
        val file = yaml(PluginMetadataFiles.write(bukkit))
        assertEquals("Hud", file["name"])
        assertEquals("1.21.4", file["api-version"])
        assertEquals(true, file["folia-supported"])
        assertEquals(listOf("LuckPerms"), file["depend"])
        assertEquals(listOf("PlaceholderAPI"), file["softdepend"])
        assertEquals(listOf("Late"), file["loadbefore"])
        assertEquals(bukkit.libraries, file["libraries"])
    }

    @Test
    fun `values are quoted so a description cannot add keys to the file`() {
        val hostile = bukkit.copy(description = "line\nmain: evil.Main\n\"quoted\" \\ \u0007 \u0085", libraries = emptyList())
        val file = yaml(PluginMetadataFiles.write(hostile))
        assertEquals(hostile.description, file["description"])
        assertEquals("com.example.hud.HudPlugin", file["main"])
    }

    @Test
    fun `a Paper plugin lists server and bootstrap dependencies with load, required and join-classpath`() {
        val paper = bukkit.copy(
            flavour = PluginFlavour.PAPER,
            loader = "com.example.hud.SculkLibraryLoader",
            bootstrapper = "com.example.hud.HudBootstrap",
            dependencies = listOf(
                PluginDependency("Registry", load = LoadOrder.BEFORE, bootstrap = true),
                PluginDependency("Late", required = true, load = LoadOrder.AFTER, joinClasspath = false),
            ),
            libraries = emptyList(),
        )
        val file = yaml(PluginMetadataFiles.write(paper))
        assertEquals("com.example.hud.SculkLibraryLoader", file["loader"])
        assertEquals("com.example.hud.HudBootstrap", file["bootstrapper"])
        val dependencies = file["dependencies"] as Map<*, *>
        assertEquals(
            mapOf("load" to "BEFORE", "required" to true, "join-classpath" to true),
            (dependencies["bootstrap"] as Map<*, *>)["Registry"],
        )
        assertEquals(mapOf("load" to "AFTER", "required" to true, "join-classpath" to false), (dependencies["server"] as Map<*, *>)["Late"])
        assertFalse("libraries" in file)
    }

    @Test
    fun `a Velocity plugin is JSON with an id derived from its name and optional dependencies`() {
        val velocity = PluginMetadata(
            flavour = PluginFlavour.VELOCITY,
            name = "Network Hub",
            version = "2.0",
            main = "com.example.hub.Hub",
            dependencies = listOf(PluginDependency("luckperms", required = false)),
        )
        val json = Json.parseToJsonElement(PluginMetadataFiles.write(velocity)).jsonObject
        assertEquals("network-hub", json["id"]?.jsonPrimitive?.content)
        assertEquals("com.example.hub.Hub", json["main"]?.jsonPrimitive?.content)
        val dependency = json["dependencies"]?.jsonArray?.single()?.jsonObject
        assertEquals("true", dependency?.get("optional")?.jsonPrimitive?.content)
    }

    @Test
    fun `every problem with a block is reported at once`() {
        val broken = bukkit.copy(
            name = "Bad/Name",
            main = "not a class",
            apiVersion = "latest",
            bootstrapper = "com.example.Boot",
            dependencies = listOf(PluginDependency("Late", required = true, load = LoadOrder.AFTER)),
        )
        val problems = PluginMetadataFiles.problems(broken)
        assertEquals(5, problems.size, problems.joinToString("\n"))
        assertThrows<IllegalArgumentException> { PluginMetadataFiles.write(broken) }
    }

    @Test
    fun `Paper and Bukkit-style plugins need an api-version and Velocity plugins need no loader`() {
        assertTrue(PluginMetadataFiles.problems(bukkit.copy(apiVersion = null)).single().contains("api-version"))
        val velocity = bukkit.copy(flavour = PluginFlavour.VELOCITY, apiVersion = null, dependencies = emptyList())
        assertTrue(PluginMetadataFiles.problems(velocity).single().contains("no library loader"))
    }

    @Test
    fun `a Velocity id starts with a letter whatever the name starts with`() {
        assertEquals("sculk-hub", PluginMetadataFiles.velocityId("1Sculk Hub"))
    }
}
