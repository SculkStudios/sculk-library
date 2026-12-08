package studio.sculk.tooling.migrate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MigratorTest {
    private val plugin = """
        package com.example

        import studio.sculk.SculkResult
        import studio.sculk.discord.message.*
        import studio.sculk.discord.webhook.*
        import studio.sculk.discord.webhook.DiscordWebhook
        import studio.sculk.gui.Gui
        import studio.sculk.platform.SculkPlugin

        class Example : SculkPlugin() {
            override fun setup() {
                +helpCommand
                val failed = SculkResult.failure("no")
            }
        }
    """.trimIndent()

    @Test
    fun `known imports move, folded wildcard imports collapse and the renamed class follows`() {
        val result = Migrator.migrateSource("src/main/kotlin/Example.kt", plugin)
        val text = result.rewritten
        assertTrue(text.contains("import studio.sculk.paper.SculkPaperPlugin\n"), text)
        assertTrue(text.contains("class Example : SculkPaperPlugin()"), text)
        assertTrue(text.contains("import studio.sculk.discord.DiscordWebhook\n"), text)
        assertEquals(1, Regex("import studio\\.sculk\\.discord\\.\\*").findAll(text).count(), text)
        assertTrue(text.contains("import studio.sculk.gui.Gui"), "an unknown 5.x import is left for a person")
        assertTrue(text.contains("import studio.sculk.SculkResult\n"))
    }

    @Test
    fun `what cannot be rewritten safely is reported with its line`() {
        val notes = Migrator.migrateSource("Example.kt", plugin).notes.map { "${it.line}: ${it.message}" }
        listOf(
            "7: studio.sculk.gui.Gui is Sculk 5 API",
            "8: studio.sculk.platform.SculkPlugin: override fun setup() becomes override suspend fun start()",
            "12: unaryPlus registration is gone",
            "13: SculkResult.Failure is a sealed hierarchy",
            "4: studio.sculk.discord.message: Text and Row were renamed",
        ).forEach { expected -> assertTrue(notes.any { it.startsWith(expected) }, "$expected in $notes") }
    }

    @Test
    fun `a second run changes nothing`() {
        val once = Migrator.migrateSource("Example.kt", plugin).rewritten
        val twice = Migrator.migrateSource("Example.kt", once)
        assertFalse(twice.changed, twice.edits.toString())
    }

    @Test
    fun `Java imports keep their semicolons`() {
        val java = "import studio.sculk.packets.PacketDirection;\r\nclass A {}\r\n"
        assertEquals("import studio.sculk.packet.PacketDirection;\r\nclass A {}\r\n", Migrator.migrateSource("A.java", java).rewritten)
    }

    @Test
    fun `build files move JitPack coordinates to Central and catalog versions to 6`() {
        val build = """
            repositories { maven("https://jitpack.io") }
            dependencies {
                implementation(platform("com.github.SculkStudios.sculk-library:sculk-bom:5.2.0"))
                implementation("com.github.SculkStudios.sculk-library:sculk-platform")
                implementation("com.github.SculkStudios.sculk-library:sculk-integrations:5.2.0")
            }
        """.trimIndent()
        val result = Migrator.migrateBuildFile("build.gradle.kts", build, "6.0.0")
        assertTrue(result.rewritten.contains("platform(\"studio.sculk:sculk-bom:6.0.0\")"), result.rewritten)
        assertTrue(result.rewritten.contains("\"studio.sculk:sculk-paper\""), result.rewritten)
        assertTrue(result.rewritten.contains("com.github.SculkStudios.sculk-library:sculk-integrations:5.2.0"), "a split artifact is left")
        assertEquals(listOf(1, 5), result.notes.map { it.line })

        val catalog = "[versions]\nsculk = \"5.2.0\"\n[libraries]\n" +
            "sculk-text = { module = \"com.github.SculkStudios.sculk-library:sculk-text\", version.ref = \"sculk\" }\n"
        val migrated = Migrator.migrateBuildFile("gradle/libs.versions.toml", catalog, "6.0.0").rewritten
        assertTrue(migrated.contains("sculk = \"6.0.0\""), migrated)
        assertTrue(migrated.contains("module = \"studio.sculk:sculk-text\""), migrated)
    }
}
