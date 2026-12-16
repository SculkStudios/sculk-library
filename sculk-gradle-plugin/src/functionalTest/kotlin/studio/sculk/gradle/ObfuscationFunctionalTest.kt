package studio.sculk.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile

/**
 * A Paper plugin with a `@Serializable` config, a listener and a command, obfuscated with ProGuard from Maven Central
 * under the library loader, checked by its own Doctor checks and by a probe that round-trips the config from inside
 * the obfuscated jar. Runs on the newest Gradle only: ProGuard makes each build slower than the other fixtures.
 */
class ObfuscationFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private val sculkVersion = System.getProperty("sculk.version")
    private val repository = System.getProperty("sculk.repository")
    private val paperApi = System.getProperty("sculk.paperApi")
    private val kotlinVersion = System.getProperty("sculk.kotlinVersion")
    private val serializationVersion = System.getProperty("sculk.serializationVersion")
    private val gradleVersion = System.getProperty("sculk.gradleVersions").split(',').last()

    private fun write(path: String, text: String) = projectDir.resolve(path).apply {
        parentFile.mkdirs()
    }.writeText(text.trimIndent() + "\n")

    private fun fixture(
        obfuscate: String,
        checks: String,
        probe: String = "probe(\"com.example.shop.ConfigProbe\")",
        shade: Boolean = false,
    ) {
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
        write(
            "build.gradle.kts",
            """
            import org.jetbrains.kotlin.gradle.dsl.JvmTarget
            import studio.sculk.tooling.PluginFlavour

            plugins {
                kotlin("jvm") version "$kotlinVersion"
                kotlin("plugin.serialization") version "$kotlinVersion"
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
                ${if (shade) "implementation" else "sculkLibrary"}("org.jetbrains.kotlinx:kotlinx-serialization-json:$serializationVersion")
            }

            sculk {
                flavour = PluginFlavour.PAPER
                mainClass = "com.example.shop.ShopPlugin"
                modules("paper")
                ${if (shade) "packaging = studio.sculk.tooling.Packaging.SHADE" else ""}
                $obfuscate
                doctor {
                    $probe
                    requireStrings("%%__USER__%%")
                    requireMetadataVersion()
                    maxClassVersion = 65
                    check("shop:lookup-renamed") { jar ->
                        if ("com.example.shop.Lookup" in jar.classNames) listOf("Lookup kept its name.") else emptyList()
                    }
                    $checks
                }
            }
            """,
        )
        write(
            "src/main/resources/META-INF/services/com.example.shop.PriceSource",
            "com.example.shop.LocalPrice",
        )
        write(
            "src/main/kotlin/com/example/shop/Shop.kt",
            """
            package com.example.shop

            import io.papermc.paper.command.brigadier.BasicCommand
            import io.papermc.paper.command.brigadier.CommandSourceStack
            import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
            import kotlinx.serialization.Serializable
            import kotlinx.serialization.json.Json
            import org.bukkit.event.EventHandler
            import org.bukkit.event.Listener
            import org.bukkit.event.player.PlayerJoinEvent
            import org.bukkit.plugin.java.JavaPlugin

            @Serializable
            data class Settings(val greeting: String, val limit: Int, val mode: Mode)

            @Serializable
            enum class Mode { FAST, SAFE }

            @Serializable
            data class Named(val count: Int) {
                companion object Factory
            }

            @Serializable
            object Singleton

            object Licence {
                const val USER = "%%__USER__%%"
            }

            class Reflected

            class Lookup {
                fun find(name: String): Class<*> = Class.forName(name)
            }

            class JoinListener : Listener {
                @EventHandler
                fun onJoin(event: PlayerJoinEvent) {
                    event.player.sendMessage("Licensed to " + Licence.USER)
                }
            }

            class ShopCommand : BasicCommand {
                override fun execute(source: CommandSourceStack, args: Array<String>) {
                    source.sender.sendMessage(Json.encodeToString(Settings.serializer(), Settings("hi", args.size, Mode.FAST)))
                }
            }

            class ShopPlugin : JavaPlugin() {
                override fun onEnable() {
                    server.pluginManager.registerEvents(JoinListener(), this)
                    lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
                        event.registrar().register("shop", ShopCommand())
                    }
                }
            }

            interface PriceSource { fun price(): Int }
            class LocalPrice : PriceSource { override fun price() = 42 }

            object ConfigProbe {
                fun run() {
                    val service = PriceSource::class.java
                    check(java.util.ServiceLoader.load(service, service.classLoader).single().price() == 42)
                    val settings = Settings("hello", 3, Mode.SAFE)
                    val text = Json.encodeToString(Settings.serializer(), settings)
                    check(text == ""${'"'}{"greeting":"hello","limit":3,"mode":"SAFE"}""${'"'}) { text }
                    check(Json.decodeFromString(Settings.serializer(), text) == settings)
                    val reflective = kotlinx.serialization.serializer(Settings::class.java)
                    check(Json.decodeFromString(reflective, text) == settings)
                    val named = kotlinx.serialization.serializer(Named::class.java)
                    check(Json.decodeFromString(named, Json.encodeToString(Named.serializer(), Named(4))) == Named(4))
                    val singleton = kotlinx.serialization.serializer(Singleton::class.java)
                    check(Json.decodeFromString(singleton, "{}") === Singleton)
                    check(JoinListener::class.java.declaredMethods.any { it.isAnnotationPresent(EventHandler::class.java) })
                    Lookup().find("com.example.shop.Reflected")
                }
            }
            """,
        )
    }

    private fun runner(vararg arguments: String) = GradleRunner.create()
        .withGradleVersion(gradleVersion)
        .withTestKitDir(File(System.getProperty("sculk.testKitDir")))
        .withProjectDir(projectDir)
        .withArguments(*arguments, "--configuration-cache", "--stacktrace")

    private fun entries(jar: String): Set<String> =
        ZipFile(projectDir.resolve("build/libs/$jar")).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }

    @Test
    fun `an obfuscated plugin renames only its own classes and still serialises its config from the finished jar`() {
        fixture(obfuscate = "obfuscate { keep(\"com.example.shop.Reflected\") }", checks = "")
        val first = runner("build").build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":sculkObfuscate")?.outcome, first.output)
        assertEquals(TaskOutcome.SUCCESS, first.task(":sculkProbe")?.outcome, first.output)
        assertEquals(TaskOutcome.SUCCESS, first.task(":sculkDoctor")?.outcome, first.output)

        val shipped = entries("fixture-1.0.jar")
        listOf("ShopPlugin", "SculkLibraryLoader", "ConfigProbe", "Reflected").forEach { kept ->
            assertTrue("com/example/shop/$kept.class" in shipped, "$kept keeps its name: $shipped")
        }
        listOf("Lookup", "Settings", "JoinListener", "ShopCommand").forEach { renamed ->
            assertFalse("com/example/shop/$renamed.class" in shipped, "$renamed is renamed: $shipped")
        }
        assertFalse(shipped.any { it.startsWith("kotlin/") || it.startsWith("studio/sculk/") }, shipped.toString())
        assertTrue("com/example/shop/Lookup.class" in entries("fixture-1.0-unobfuscated.jar"))
        val yml = ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { zip ->
            zip.getInputStream(zip.getEntry("paper-plugin.yml")).readBytes().toString(Charsets.UTF_8)
        }
        assertTrue(yml.contains("main: \"com.example.shop.ShopPlugin\""), yml)

        val mapping = projectDir.resolve("build/sculk/mapping/fixture-1.0.txt").readText()
        val renamedLookup = Regex("^com\\.example\\.shop\\.Lookup -> com\\.example\\.shop\\.\\w+:$", RegexOption.MULTILINE)
        assertTrue(renamedLookup.containsMatchIn(mapping), mapping)
        val doctor = projectDir.resolve("build/reports/sculk/doctor.json").readText()
        assertTrue(doctor.contains("\"errors\": 0"), doctor)
        assertTrue(doctor.contains("\"id\": \"shop:lookup-renamed\""), doctor)
        assertTrue(doctor.contains("\"id\": \"sculk:required-string\""), doctor)

        val second = runner("build").build()
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
    }

    @Test
    fun `relocated serialization finds companions and objects in the obfuscated jar`() {
        for (prefix in listOf("com.example.shop.libs", "custom.hidden")) {
            val relocation = if (prefix == "custom.hidden") "relocationPrefix = \"$prefix\"" else ""
            fixture("obfuscate { keep(\"com.example.shop.Reflected\") }\nmetrics { bstats(12345) }\n$relocation", "", shade = true)
            val result = runner("sculkProbe").build()
            assertEquals(TaskOutcome.SUCCESS, result.task(":sculkProbe")?.outcome, result.output)
            val shipped = entries("fixture-1.0.jar")
            assertTrue("${prefix.replace('.', '/')}/kotlinx/serialization/KSerializer.class" in shipped)
            assertFalse("com/example/shop/Settings.class" in shipped)
            assertFalse("kotlinx/serialization/KSerializer.class" in shipped)
            assertFalse(shipped.any { "/testing/" in it }, shipped.filter { "/testing/" in it }.toString())
            listOf("META-INF/LICENSE-sculk-studio.txt", "META-INF/LICENSE-bstats.txt").forEach { assertTrue(it in shipped, it) }
        }
    }

    @Test
    fun `changing a nested keep file rebuilds both the release jar and mapping with the build cache enabled`() {
        val included = projectDir.resolve("api.pro")
        write("release.pro", "-include '${included.invariantSeparatorsPath}'")
        fixture("obfuscate { rulesFile(\"release.pro\") }", "")
        val mapping = projectDir.resolve("build/sculk/mapping/fixture-1.0.txt")
        val name = "com.example.shop.Reflected"
        write("api.pro", "# no keeps")
        runner("sculkObfuscate", "--build-cache").build()
        assertFalse("com/example/shop/Reflected.class" in entries("fixture-1.0.jar"))
        assertFalse(mapping.readText().contains("$name -> $name:"))

        write("api.pro", "-keep class $name { *; }")
        for (tasks in listOf(listOf("sculkObfuscate"), listOf("clean", "sculkObfuscate"))) {
            val result = runner(*tasks.toTypedArray(), "--build-cache").build()
            assertEquals(TaskOutcome.SUCCESS, result.task(":sculkObfuscate")?.outcome, result.output)
            assertTrue("com/example/shop/Reflected.class" in entries("fixture-1.0.jar"))
            assertTrue(mapping.readText().contains("$name -> $name:"))
        }
    }

    @Test
    fun `wildcard checks name every missing API class even when other classes remain in the package`() {
        write("src/main/java/com/example/shop/api/Shop.java", "package com.example.shop.api; public interface Shop {}")
        write("src/main/java/com/example/shop/api/Price.java", "package com.example.shop.api; public interface Price {}")
        val check = "keptNames(\"com.example.shop.api.*\")"
        for (rule in listOf("", "rule(\"-repackageclasses com.example.shop.hidden\")")) {
            fixture("obfuscate { keep(\"com.example.shop.api.Shop\"); $rule }", check)
            val failed = runner("sculkDoctor").buildAndFail()
            assertEquals(TaskOutcome.FAILED, failed.task(":sculkDoctor")?.outcome, failed.output)
            assertTrue(failed.output.contains("com.example.shop.api.Price is not in the jar under its name"), failed.output)
        }
        fixture("obfuscate { keep(\"com.example.shop.api.**\") }", check)
        val passed = runner("sculkDoctor").build()
        assertEquals(TaskOutcome.SUCCESS, passed.task(":sculkDoctor")?.outcome, passed.output)
    }

    @Test
    fun `a missing keep rule fails the probe with a readable stack trace and failing checks fail the Doctor`() {
        val failing = listOf("forbidPackages(\"com.example.shop\")", "check(\"shop:always\") { listOf(\"This check always fails.\") }")
        fixture(obfuscate = "obfuscate()", checks = failing.joinToString("\n                    "))
        val result = runner("build", "--continue").buildAndFail()
        val output = result.output
        assertEquals(TaskOutcome.FAILED, result.task(":sculkProbe")?.outcome, output)
        assertEquals(TaskOutcome.FAILED, result.task(":sculkDoctor")?.outcome, output)
        assertTrue(output.contains("The probe com.example.shop.ConfigProbe failed"), output)
        assertTrue(output.contains("java.lang.ClassNotFoundException: com.example.shop.Reflected"), output)
        assertTrue(output.contains("at com.example.shop.Lookup.find("), output)
        assertTrue(output.contains("shop:always"), output)
        assertTrue(output.contains("sculk:forbidden-package"), output)
    }

    @Test
    fun `a probe in the test source set runs against the obfuscated jar from outside it and the release checks pass`() {
        val checks = listOf(
            "keptNames(\"com.example.shop.ShopPlugin\", \"com.example.shop.Reflected\")",
            "renamed(\"com.example.shop.licence\")",
            "onlyPackages(\"com.example.shop\")",
            "metadataVersionNot(\"0.9\")",
        )
        fixture(
            obfuscate = "obfuscate { keep(\"com.example.shop.Reflected\"); rule(\"-repackageclasses com.example.shop.obf\") }",
            checks = checks.joinToString("\n                    "),
            probe = "probe(\"com.example.shop.ReleaseProbe\", \"test\")",
        )
        write(
            "src/main/kotlin/com/example/shop/licence/Gate.kt",
            """
            package com.example.shop.licence

            class Gate {
                fun open(): Boolean = System.getProperty("shop.licence") != null
            }
            """,
        )
        write(
            "src/test/kotlin/com/example/shop/ReleaseProbe.kt",
            """
            package com.example.shop

            import java.nio.file.Path
            import java.util.zip.ZipFile

            object ReleaseProbe {
                fun run(jar: Path) {
                    val entries = ZipFile(jar.toFile()).use { zip -> zip.entries().asSequence().map { it.name }.toList() }
                    check("com/example/shop/ShopPlugin.class" in entries) { entries.toString() }
                    check(entries.none { it.contains("ReleaseProbe") }) { entries.toString() }
                    check(Reflected::class.java.classLoader !== ReleaseProbe::class.java.classLoader)
                }
            }
            """,
        )
        val result = runner("sculkProbe", "sculkDoctor").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":sculkProbe")?.outcome, result.output)
        assertEquals(TaskOutcome.SUCCESS, result.task(":sculkDoctor")?.outcome, result.output)

        val shipped = entries("fixture-1.0.jar")
        assertFalse(shipped.any { it.contains("ReleaseProbe") }, shipped.toString())
        assertFalse(shipped.any { it.startsWith("com/example/shop/licence/") && it.endsWith(".class") }, shipped.toString())
        val doctor = projectDir.resolve("build/reports/sculk/doctor.json").readText()
        assertTrue(doctor.contains("\"errors\": 0"), doctor)
        listOf("kept-name", "renamed", "unexpected-package", "stale-metadata-version").forEach { id ->
            assertTrue(doctor.contains("\"id\": \"sculk:$id\""), doctor)
        }
    }
}
