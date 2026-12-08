package studio.sculk.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.imageio.ImageIO

/**
 * The resource pack build and typed assets, the compatibility report with the Doctor's SD007, and Migrate,
 * each in a small project built as an author would, with the configuration cache on, on the oldest supported
 * Gradle and on the wrapper's.
 */
class AuthorToolsFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private val sculkVersion = System.getProperty("sculk.version")
    private val repository = System.getProperty("sculk.repository")
    private val paperApi = System.getProperty("sculk.paperApi")
    private val paperApiNewer = System.getProperty("sculk.paperApiNewer")
    private val kotlinVersion = System.getProperty("sculk.kotlinVersion")

    private fun write(path: String, text: String) = projectDir.resolve(path).apply {
        parentFile.mkdirs()
    }.writeText(text.trimIndent() + "\n")

    private fun settings() {
        write("gradle.properties", "org.gradle.jvmargs=-Xmx768m\norg.gradle.daemon.idletimeout=120000\nkotlin.daemon.jvmargs=-Xmx768m")
        write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    exclusiveContent {
                        forRepository { maven("$repository") }
                        filter { includeGroup("studio.sculk") }
                    }
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    exclusiveContent {
                        forRepository { maven("$repository") }
                        filter { includeGroup("studio.sculk") }
                    }
                    maven("https://repo.papermc.io/repository/maven-public/") {
                        content {
                            includeGroupAndSubgroups("io.papermc")
                            includeGroup("net.md-5")
                            includeGroup("com.mojang")
                        }
                    }
                    mavenCentral()
                }
            }
            rootProject.name = "fixture"
            """,
        )
    }

    private fun runner(gradleVersion: String, vararg arguments: String) = GradleRunner.create()
        .withGradleVersion(gradleVersion)
        .withTestKitDir(File(System.getProperty("sculk.testKitDir")))
        .withProjectDir(projectDir)
        .withArguments(*arguments, "--configuration-cache", "--stacktrace")

    private fun png(): ByteArray = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", it)
    }
        .toByteArray()

    private fun jarEntries(): Set<String> = ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { zip ->
        zip.entries().asSequence().map { it.name }.toSet()
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a resource pack builds to the same bytes twice, lands in the jar, and its typed assets compile in explicit API mode`(
        gradleVersion: String,
    ) {
        settings()
        write(
            "build.gradle.kts",
            """
            import org.jetbrains.kotlin.gradle.dsl.JvmTarget
            import studio.sculk.tooling.PluginFlavour

            plugins {
                kotlin("jvm") version "$kotlinVersion"
                id("studio.sculk") version "$sculkVersion"
            }

            version = "1.0"

            kotlin {
                explicitApi()
                compilerOptions { jvmTarget = JvmTarget.JVM_21 }
            }
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
            }

            sculk {
                flavour = PluginFlavour.PAPER
                mainClass = "com.example.hud.HudPlugin"
                modules("paper")
                resourcePack {
                    description = "HUD assets"
                }
            }
            """,
        )
        write(
            "src/main/kotlin/com/example/hud/HudPlugin.kt",
            """
            package com.example.hud

            public class HudPlugin : org.bukkit.plugin.java.JavaPlugin() {
                override fun onEnable() {
                    logger.info(Assets.Sounds.UI_CLICK + Assets.Fonts.HUD + Assets.Glyphs.HUD_COIN + Assets.ItemModels.RUBY)
                }
            }
            """,
        )
        val pack = "src/main/resourcepack/assets/hud"
        write("$pack/sounds.json", """{"ui.click": {"sounds": ["hud:ui/click"]}}""")
        write(
            "$pack/font/hud.json",
            """{"providers": [{"type": "bitmap", "file": "hud:font/coin.png", "ascent": 7, "chars": ["\uE000"]}]}""",
        )
        write("$pack/items/ruby.json", """{"model": {"type": "minecraft:model", "model": "hud:item/ruby"}}""")
        write("$pack/models/item/ruby.json", """{"parent": "minecraft:item/generated", "textures": {"layer0": "hud:item/ruby"}}""")
        projectDir.resolve("$pack/sounds/ui/click.ogg").apply { parentFile.mkdirs() }.writeBytes(byteArrayOf(0x4f, 0x67, 0x67, 0x53))
        projectDir.resolve("$pack/textures/font/coin.png").apply { parentFile.mkdirs() }.writeBytes(png())
        projectDir.resolve("$pack/textures/item/ruby.png").apply { parentFile.mkdirs() }.writeBytes(png())

        val first = runner(gradleVersion, "build").build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":sculkResourcePack")?.outcome, first.output)
        assertEquals(TaskOutcome.SUCCESS, first.task(":sculkDoctor")?.outcome, first.output)
        val zip = projectDir.resolve("build/sculk/resourcepack/fixture.zip").readBytes()
        val sha1 = MessageDigest.getInstance("SHA-1").digest(zip).joinToString("") { "%02x".format(it) }
        assertEquals(sha1, projectDir.resolve("build/sculk/resourcepack/fixture.sha1").readText().trim())

        val generated = projectDir.resolve("build/generated/sculk/assets/com/example/hud/Assets.kt").readText()
        assertTrue(generated.contains("public const val UI_CLICK: String = \"hud:ui.click\""), generated)
        assertTrue(generated.contains("public const val HUD_COIN: String = \"\\uE000\""), generated)
        val entries = jarEntries()
        assertTrue("META-INF/sculk/resourcepacks/fixture.zip" in entries, entries.toString())
        assertTrue("com/example/hud/Assets\$Sounds.class" in entries, entries.toString())
        val properties = ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { jar ->
            jar.getInputStream(jar.getEntry("META-INF/sculk/resourcepacks/fixture.properties")).readBytes().toString(Charsets.UTF_8)
        }
        assertTrue(properties.contains("sha1=$sha1\n"), properties)
        ZipFile(projectDir.resolve("build/sculk/resourcepack/fixture.zip")).use { packZip ->
            val meta = packZip.getInputStream(packZip.getEntry("pack.mcmeta")).readBytes().toString(Charsets.UTF_8)
            assertTrue(meta.contains("\"pack_format\": 46") && meta.contains("\"max_format\": [104, 0]"), meta)
        }

        val second = runner(gradleVersion, "build").build()
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":sculkResourcePack")?.outcome, second.output)

        val rebuilt = runner(gradleVersion, "clean", "sculkResourcePack", "--no-build-cache").build()
        assertEquals(TaskOutcome.SUCCESS, rebuilt.task(":sculkResourcePack")?.outcome, rebuilt.output)
        assertArrayEquals(zip, projectDir.resolve("build/sculk/resourcepack/fixture.zip").readBytes(), "a rebuild gives the same bytes")
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `declared glyphs and the shift font join the pack, their manifest lands in the jar, and glyph tags are typed`(
        gradleVersion: String,
    ) {
        settings()
        write(
            "build.gradle.kts",
            """
            import org.jetbrains.kotlin.gradle.dsl.JvmTarget
            import studio.sculk.tooling.PluginFlavour

            plugins {
                kotlin("jvm") version "$kotlinVersion"
                id("studio.sculk") version "$sculkVersion"
            }

            version = "1.0"

            kotlin {
                explicitApi()
                compilerOptions { jvmTarget = JvmTarget.JVM_21 }
            }
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
            }

            sculk {
                flavour = PluginFlavour.PAPER
                mainClass = "com.example.hud.HudPlugin"
                modules("paper")
                resourcePack {
                    glyph("heart", "fixture:font/heart.png", 7)
                    glyph("coin", "fixture:font/coin.png", 8, 9)
                    shiftFont = true
                }
            }
            """,
        )
        write(
            "src/main/kotlin/com/example/hud/HudPlugin.kt",
            """
            package com.example.hud

            public class HudPlugin : org.bukkit.plugin.java.JavaPlugin() {
                override fun onEnable() {
                    logger.info(Assets.GlyphTags.HEART + Assets.GlyphTags.COIN + Assets.Fonts.FIXTURE_GLYPHS + Assets.ItemModels.RUBY)
                }
            }
            """,
        )
        val pack = "src/main/resourcepack/assets/fixture"
        write(
            "$pack/items/ruby.json",
            """
            {"model": {"type": "minecraft:select", "property": "minecraft:display_context",
              "cases": [{"when": "gui", "model": {"type": "minecraft:model", "model": "fixture:item/ruby"}}],
              "fallback": {"type": "minecraft:model", "model": "fixture:item/ruby"}}}
            """,
        )
        write("$pack/models/item/ruby.json", """{"parent": "minecraft:item/generated", "textures": {"layer0": "fixture:item/ruby"}}""")
        write("$pack/equipment/ruby.json", """{"layers": {"humanoid": [{"texture": "fixture:ruby"}]}}""")
        write("$pack/sounds.json", """{"ui.click": {"sounds": ["fixture:ui/click"]}}""")
        projectDir.resolve("$pack/sounds/ui/click.ogg").apply { parentFile.mkdirs() }.writeBytes(byteArrayOf(0x4f, 0x67, 0x67, 0x53))
        projectDir.resolve("$pack/textures/item/ruby.png").apply { parentFile.mkdirs() }.writeBytes(png())
        projectDir.resolve("$pack/textures/entity/equipment/humanoid/ruby.png").apply { parentFile.mkdirs() }.writeBytes(png())
        projectDir.resolve("$pack/textures/font/heart.png").apply { parentFile.mkdirs() }.writeBytes(inked(8, 8, 5))
        projectDir.resolve("$pack/textures/font/coin.png").apply { parentFile.mkdirs() }.writeBytes(inked(16, 16, 16))

        val result = runner(gradleVersion, "build").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":sculkResourcePack")?.outcome, result.output)
        val generated = projectDir.resolve("build/generated/sculk/assets/com/example/hud/Assets.kt").readText()
        assertTrue(generated.contains("public const val HEART: String = \"<glyph:heart>\""), generated)
        assertTrue(generated.contains("public object GlyphTags {"), generated)
        ZipFile(projectDir.resolve("build/sculk/resourcepack/fixture.zip")).use { packZip ->
            val font = packZip.getInputStream(packZip.getEntry("assets/fixture/font/glyphs.json")).readBytes().toString(Charsets.UTF_8)
            assertTrue(font.contains("\"file\": \"fixture:font/coin.png\"") && font.contains("\"height\": 9"), font)
            assertTrue(packZip.getEntry("assets/sculk/font/shift.json") != null)
        }
        val manifest = ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { jar ->
            jar.getInputStream(jar.getEntry("META-INF/sculk/resourcepacks/fixture.glyphs.json")).readBytes().toString(Charsets.UTF_8)
        }
        // coin: 16 inked columns drawn 9 pixels tall advance 10; heart: 5 inked columns of 8 advance 6.
        assertTrue(manifest.contains("\"advance\": 10") && manifest.contains("\"advance\": 6"), manifest)
        assertTrue(manifest.contains("\"shift_font\": \"sculk:shift\""), manifest)
    }

    private fun inked(width: Int, height: Int, columns: Int): ByteArray = ByteArrayOutputStream().also { out ->
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until columns) for (y in 0 until height) image.setRGB(x, y, 0xFF336699.toInt())
        ImageIO.write(image, "png", out)
    }.toByteArray()

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a broken resource pack fails the build with every problem`(gradleVersion: String) {
        settings()
        write(
            "build.gradle.kts",
            """
            plugins {
                id("studio.sculk") version "$sculkVersion"
            }

            sculk { mainClass = "com.example.Main" }
            """,
        )
        write("src/main/resourcepack/assets/demo/models/item/a.json", """{"textures": {"layer0": "demo:item/missing"}}""")
        write("src/main/resourcepack/assets/demo/sounds.json", """{"x": {"sounds": ["demo:gone"],}}""")
        write(
            "src/main/resourcepack/assets/demo/items/bed.json",
            """{"model": {"type": "minecraft:special", "model": {"type": "minecraft:bed", "texture": "minecraft:red"}, "base": "minecraft:item/red_bed"}}""",
        )
        val result = runner(gradleVersion, "sculkResourcePack").buildAndFail()
        assertTrue(result.output.contains("PR001: the special model 'bed' was removed in 26.2"), result.output)
        assertTrue(result.output.contains("texture 'demo:item/missing' has no assets/demo/textures/item/missing.png"), result.output)
        assertTrue(result.output.contains("assets/demo/sounds.json: not well-formed JSON"), result.output)
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `Paper API newer than the api-version is reported and fails the Doctor until the api-version is raised`(gradleVersion: String) {
        settings()
        fun build(apiVersion: String) = write(
            "build.gradle.kts",
            """
            plugins {
                id("studio.sculk") version "$sculkVersion"
            }

            version = "1.0"
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApiNewer")
            }

            sculk {
                mainClass = "com.example.Main"
                apiVersion = "$apiVersion"
                modules("paper")
            }
            """,
        )
        build("1.21.4")
        write(
            "src/main/java/com/example/Main.java",
            """
            package com.example;

            public final class Main extends org.bukkit.plugin.java.JavaPlugin {
                @Override
                public void onEnable() {
                    getLogger().info("forces default game mode: " + org.bukkit.Bukkit.forcesDefaultGameMode());
                }
            }
            """,
        )
        val report = runner(gradleVersion, "sculkCompatibility").build()
        assertEquals(TaskOutcome.SUCCESS, report.task(":sculkCompatibility")?.outcome, report.output)
        val text = projectDir.resolve("build/reports/sculk/compatibility.txt").readText()
        assertTrue(text.contains("api-version must be at least 1.21.11"), text)
        assertTrue(text.contains("org.bukkit.Bukkit#forcesDefaultGameMode()Z"), text)
        assertTrue(text.contains("1.21.4 MISSING  1.21.11 ok"), text)
        val json = projectDir.resolve("build/reports/sculk/compatibility.json").readText()
        assertTrue(json.contains("\"requiredApiVersion\": \"1.21.11\"") && json.contains("\"usedBy\": [\"com.example.Main\"]"), json)

        val failed = runner(gradleVersion, "build").buildAndFail()
        assertEquals(TaskOutcome.FAILED, failed.task(":sculkDoctor")?.outcome, failed.output)
        assertTrue(failed.output.contains("SD007 api-version-below-usage: api-version is 1.21.4"), failed.output)

        build("1.21.11")
        val fixed = runner(gradleVersion, "build").build()
        assertEquals(TaskOutcome.SUCCESS, fixed.task(":sculkDoctor")?.outcome, fixed.output)
        assertFalse(projectDir.resolve("build/reports/sculk/doctor.txt").readText().contains("SD007"))
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `Migrate reports a Sculk 5 project, rewrites it only with --apply, and changes nothing the second time`(gradleVersion: String) {
        settings()
        write(
            "build.gradle.kts",
            """
            plugins {
                id("studio.sculk") version "$sculkVersion"
            }

            sculk { mainClass = "com.example.Example" }

            dependencies {
                compileOnly("com.github.SculkStudios.sculk-library:sculk-platform:5.2.0")
            }
            """,
        )
        val old = """
            package com.example

            import studio.sculk.discord.webhook.DiscordWebhook
            import studio.sculk.gui.Gui
            import studio.sculk.packets.PacketDirection
            import studio.sculk.platform.SculkPlugin

            class Example : SculkPlugin() {
                override fun setup() {
                    val direction = PacketDirection.values()
                }
            }
        """
        write("src/main/kotlin/com/example/Example.kt", old)

        val dryRun = runner(gradleVersion, "sculkMigrate").build()
        assertTrue(dryRun.output.contains("would rewrite 2 files"), dryRun.output)
        assertTrue(dryRun.output.contains("src/main/kotlin/com/example/Example.kt:4: studio.sculk.gui.Gui is Sculk 5 API"), dryRun.output)
        assertEquals(old.trimIndent() + "\n", projectDir.resolve("src/main/kotlin/com/example/Example.kt").readText())

        val applied = runner(gradleVersion, "sculkMigrate", "--apply").build()
        assertTrue(applied.output.contains("rewrote 2 files"), applied.output)
        assertEquals(
            """
            package com.example

            import studio.sculk.discord.DiscordWebhook
            import studio.sculk.gui.Gui
            import studio.sculk.packet.PacketDirection
            import studio.sculk.paper.SculkPaperPlugin

            class Example : SculkPaperPlugin() {
                override fun setup() {
                    val direction = PacketDirection.values()
                }
            }
            """.trimIndent() + "\n",
            projectDir.resolve("src/main/kotlin/com/example/Example.kt").readText(),
        )
        assertTrue(projectDir.resolve("build.gradle.kts").readText().contains("compileOnly(\"studio.sculk:sculk-paper:$sculkVersion\")"))

        val again = runner(gradleVersion, "sculkMigrate", "--apply").build()
        assertTrue(again.output.contains("rewrote 0 files"), again.output)
    }

    companion object {
        @JvmStatic
        fun gradleVersions(): List<String> = System.getProperty("sculk.gradleVersions").split(',')
    }
}
