package studio.sculk.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.util.zip.ZipFile

/** `sculk { codegen() }` in a Paper plugin built as an author would, with KSP from the Plugin Portal and the configuration cache on. */
class CodegenFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private val sculkVersion = System.getProperty("sculk.version")
    private val repository = System.getProperty("sculk.repository")
    private val paperApi = System.getProperty("sculk.paperApi")
    private val kotlinVersion = System.getProperty("sculk.kotlinVersion")
    private val kspVersion = System.getProperty("sculk.kspVersion")

    private fun write(path: String, text: String) = projectDir.resolve(path).apply {
        parentFile.mkdirs()
    }.writeText(text.trimIndent() + "\n")

    private fun fixture(withKsp: Boolean) {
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
        val ksp = if (withKsp) "id(\"com.google.devtools.ksp\") version \"$kspVersion\"" else ""
        write(
            "build.gradle.kts",
            """
            import org.jetbrains.kotlin.gradle.dsl.JvmTarget
            import studio.sculk.tooling.PluginFlavour

            plugins {
                kotlin("jvm") version "$kotlinVersion"
                $ksp
                id("studio.sculk") version "$sculkVersion"
            }

            version = "1.0"

            kotlin {
                compilerOptions {
                    jvmTarget = JvmTarget.JVM_21
                }
            }
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
            }

            sculk {
                flavour = PluginFlavour.PAPER
                mainClass = "com.example.shop.ShopPlugin"
                modules("paper", "commands-paper")
                codegen()
                optInExperimental()
            }
            """,
        )
        write(
            "src/main/kotlin/com/example/shop/Shop.kt",
            """
            package com.example.shop

            import org.bukkit.entity.Player
            import studio.sculk.codegen.Command
            import studio.sculk.codegen.Executes
            import studio.sculk.codegen.Permission
            import studio.sculk.command.PlayerContext

            @Command("shop")
            @Permission("shop.open")
            class Shop {
                @Executes
                fun open(context: PlayerContext, target: Player?) {
                    context.reply("<success>Opened for <name>.", "name" to (target?.name ?: "you"))
                }
            }

            class ShopPlugin : org.bukkit.plugin.java.JavaPlugin() {
                override fun onEnable() {
                    logger.info("Commands: " + generatedCommands(Shop()).joinToString { it.name })
                }
            }
            """,
        )
    }

    private fun runner(gradleVersion: String, vararg arguments: String) = GradleRunner.create()
        .withGradleVersion(gradleVersion)
        .withTestKitDir(File(System.getProperty("sculk.testKitDir")))
        .withProjectDir(projectDir)
        .withArguments(*arguments, "--configuration-cache", "--stacktrace")

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `codegen compiles annotated commands into the plugin and ships nothing of itself`(gradleVersion: String) {
        fixture(withKsp = true)
        val first = runner(gradleVersion, "build").build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":kspKotlin")?.outcome, first.output)
        // The experimental annotations compile without @OptIn because sculk { optInExperimental() } opted in.
        assertFalse(Regex("Shop\\.kt.*needs opt-in").containsMatchIn(first.output), first.output)
        assertEquals(TaskOutcome.SUCCESS, first.task(":sculkDoctor")?.outcome, first.output)
        val generated = projectDir.resolve("build/generated/ksp/main/kotlin/com/example/shop/ShopSculkCommand.kt").readText()
        assertTrue(generated.contains("import studio.sculk.command.paper.onlinePlayer"), generated)
        assertTrue(generated.contains("val argument0 = onlinePlayer(\"target\").optional()"), generated)

        val entries =
            ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }
        assertTrue("com/example/shop/SculkGeneratedKt.class" in entries, entries.toString())
        assertFalse(entries.any { it.startsWith("studio/sculk/codegen/") }, entries.toString())
        val loader = projectDir.resolve("build/generated/sculk/loader/com/example/shop/SculkLibraryLoader.java").readText()
        assertTrue(loader.contains("\"studio.sculk:sculk-commands-paper:$sculkVersion\","), loader)
        assertFalse(loader.contains("sculk-codegen"), loader)

        val second = runner(gradleVersion, "build").build()
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
    }

    @Test
    fun `distinct flag spellings reach the right parameters in either sender order`() {
        fixture(withKsp = true)
        projectDir.resolve("build.gradle.kts").appendText(
            """
            tasks.register<JavaExec>("exerciseFlags") {
                classpath = sourceSets.main.get().output + configurations.compileClasspath.get()
                mainClass = "com.example.shop.ShopKt"
            }
            """.trimIndent(),
        )
        write(
            "src/main/kotlin/com/example/shop/Shop.kt",
            """
            package com.example.shop

            import studio.sculk.codegen.*
            import studio.sculk.command.*

            @Command("shop")
            class Shop {
                var called = ""
                @Executes
                fun player(context: PlayerContext, @Arg("dry-run") @Flag(short = "d") dash: Boolean, @Arg("dry_run") @Flag under: Boolean) {
                    called = "player:" + dash + ":" + under
                }
                @Executes
                fun other(@Arg("dry_run") @Flag under: Boolean, @Arg("dry-run") @Flag(short = "d") dash: Boolean) {
                    called = "other:" + dash + ":" + under
                }
            }

            class Source(override val kind: SenderKind) : CommandSource {
                override val name = "Test"
                override val uniqueId = java.util.UUID.randomUUID()
                override val audience = net.kyori.adventure.audience.Audience.empty()
                override val executionContext = studio.sculk.execution.ExecutionContext.Global
                override val platformSender = this
                override fun hasPermission(permission: String) = true
            }

            suspend fun main() {
                val shop = Shop()
                val dispatcher = CommandDispatcher()
                dispatcher.register(sculkCommand(shop))
                for ((kind, who) in listOf(SenderKind.PLAYER to "player", SenderKind.CONSOLE to "other")) {
                    dispatcher.execute(Source(kind), "shop --dry-run")
                    check(shop.called == who + ":true:false") { shop.called }
                    dispatcher.execute(Source(kind), "shop --dry_run")
                    check(shop.called == who + ":false:true") { shop.called }
                }
            }
            """,
        )
        val result = runner(gradleVersionsUnderTest().last(), "exerciseFlags").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":exerciseFlags")?.outcome, result.output)
    }

    @Test
    fun `nested and top level listeners compile independently when one is removed`() {
        fixture(withKsp = true)
        val source = "src/main/kotlin/com/example/shop"
        val imports = "package com.example.shop\nimport studio.sculk.codegen.Listen\n"
        val listener = "{ @Listen fun on(event: String) = Unit }"
        write("$source/Nested.kt", imports + "class Outer { class Listener $listener }")
        write("$source/OuterListener.kt", imports + "class OuterListener $listener")
        val directory = projectDir.resolve("build/generated/ksp/main/kotlin/com/example/shop")
        val aggregate = directory.resolve("SculkGenerated.kt")
        runner(gradleVersionsUnderTest().last(), "compileKotlin").build()
        assertTrue(directory.resolve("OuterListenerSculkListeners.kt").isFile)
        assertTrue(aggregate.readText().contains("com.example.shop.Outer.Listener"))
        assertTrue(aggregate.readText().contains("com.example.shop.OuterListener"))

        assertTrue(projectDir.resolve("$source/Nested.kt").delete())
        runner(gradleVersionsUnderTest().last(), "compileKotlin").build()
        assertTrue(directory.resolve("OuterListenerSculkListeners.kt").isFile)
        assertTrue(aggregate.readText().contains("com.example.shop.OuterListener"))
        assertFalse(aggregate.readText().contains("com.example.shop.Outer.Listener"))
    }

    @Test
    fun `codegen without the KSP plugin fails the build and says what to add`() {
        fixture(withKsp = false)
        val result = runner(gradleVersionsUnderTest().last(), "help").buildAndFail()
        assertTrue(
            result.output.contains("sculk { codegen() } compiles annotations with KSP: add id(\"com.google.devtools.ksp\")"),
            result.output,
        )
    }

    companion object {
        @JvmStatic
        fun gradleVersions(): List<String> = gradleVersionsUnderTest()

        private fun gradleVersionsUnderTest(): List<String> = System.getProperty("sculk.gradleVersions").split(',')
    }
}
