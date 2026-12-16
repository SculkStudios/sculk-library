package studio.sculk.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.TestReporter
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Builds small plugins the way an author would: the plugin and every Sculk module come from the repository
 * this checkout published into, third-party artifacts from the real repositories, with the configuration
 * cache on, on the oldest Gradle the plugin supports and on the wrapper's.
 */
class SculkPluginFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private val sculkVersion = System.getProperty("sculk.version")
    private val repository = System.getProperty("sculk.repository")
    private val paperApi = System.getProperty("sculk.paperApi")
    private val velocityApi = System.getProperty("sculk.velocityApi")

    private fun write(path: String, text: String) = projectDir.resolve(path).apply {
        parentFile.mkdirs()
    }.writeText(text.trimIndent() + "\n")

    private fun fixture(build: String, vararg sources: Pair<String, String>) {
        write("gradle.properties", "org.gradle.jvmargs=-Xmx768m\norg.gradle.daemon.idletimeout=120000")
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
                            includeGroup("com.velocitypowered")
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
        write("build.gradle.kts", build)
        sources.forEach { (path, text) -> write("src/main/java/$path", text) }
    }

    private fun runner(gradleVersion: String, vararg arguments: String) = GradleRunner.create()
        .withGradleVersion(gradleVersion)
        .withTestKitDir(File(System.getProperty("sculk.testKitDir")))
        .withProjectDir(projectDir)
        .withArguments(*arguments, "--configuration-cache", "--stacktrace", "--warning-mode=fail")

    /** Builds twice; the second build must reuse the configuration cache and find everything up to date. */
    private fun buildTwice(gradleVersion: String) {
        val first = runner(gradleVersion, "build").build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":sculkDoctor")?.outcome, first.output)
        assertFalse(first.output.contains("duplicates may be silently dropped"), first.output)
        val second = runner(gradleVersion, "build").build()
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
    }

    private fun jarEntries(): Set<String> = ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { zip ->
        zip.entries().asSequence().map { it.name }.toSet()
    }

    private fun jarText(entry: String): String = ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { zip ->
        zip.getInputStream(zip.getEntry(entry)).readBytes().toString(Charsets.UTF_8)
    }

    private fun header(flavour: String) = """
        import studio.sculk.tooling.LoadOrder
        import studio.sculk.tooling.PluginFlavour

        plugins {
            id("studio.sculk") version "$sculkVersion"
        }

        version = "1.0"
    """.trimIndent() + "\n\nsculk { flavour = PluginFlavour.$flavour }\n"

    private val bukkitMain = "com/example/hud/HudPlugin.java" to """
        package com.example.hud;

        public final class HudPlugin extends org.bukkit.plugin.java.JavaPlugin {
            @Override
            public void onEnable() {
                getLogger().info(studio.sculk.SculkResult.class.getName());
            }
        }
    """

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a Bukkit-style plugin lists its libraries in plugin yml and shades the integrations`(gradleVersion: String) {
        fixture(
            header("BUKKIT") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
            }

            sculk {
                mainClass = "com.example.hud.HudPlugin"
                foliaSupported = true
                authors.add("Daisy")
                modules("paper", "config", "luckperms", "votifier-paper")
                pluginDependency("LuckPerms") { required = false }
                pluginDependency("Votifier") { required = false }
            }
            """,
            bukkitMain,
        )
        buildTwice(gradleVersion)

        val yml = jarText("plugin.yml")
        assertTrue(yml.contains("name: \"fixture\""), yml)
        assertTrue(yml.contains("main: \"com.example.hud.HudPlugin\""), yml)
        assertTrue(yml.contains("api-version: \"1.21.4\""), yml)
        assertTrue(yml.contains("folia-supported: true"), yml)
        assertTrue(yml.contains("softdepend:\n  - \"LuckPerms\""), yml)
        assertTrue(yml.contains("  - \"studio.sculk:sculk-paper:$sculkVersion\""), yml)
        assertTrue(yml.contains("  - \"studio.sculk:sculk-core:$sculkVersion\""), yml)
        assertTrue(yml.contains("  - \"org.jetbrains.kotlin:kotlin-stdlib:"), yml)
        assertFalse(yml.contains("sculk-luckperms"), yml)
        assertTrue(yml.contains("  - \"Votifier\""), yml)
        assertTrue(yml.contains("studio.sculk:sculk-votifier:$sculkVersion"), yml)
        assertFalse(yml.contains("sculk-votifier-paper"), yml)
        assertFalse(yml.contains("io.papermc"), yml)

        val entries = jarEntries()
        assertTrue("com/example/hud/HudPlugin.class" in entries)
        assertTrue("studio/sculk/votifier/paper/PaperVotifierAdapter.class" in entries)
        assertTrue(entries.any { it.startsWith("studio/sculk/luckperms/") }, "sculk-luckperms is shaded unrelocated")
        assertFalse(
            entries.any {
                it.startsWith("studio/sculk/core/") || it == "studio/sculk/SculkResult.class"
            },
            "sculk-core is loaded, not shaded",
        )
        assertFalse(entries.any { it.startsWith("kotlin/") }, "Kotlin is loaded, not shaded")
        assertFalse(entries.any { it.startsWith("net/luckperms/") })
        assertTrue(projectDir.resolve("build/reports/sculk/doctor.json").readText().contains("\"errors\": 0"))
        assertFalse(entries.any { "/testing/" in it }, entries.filter { "/testing/" in it }.toString())
        assertOneSculkLicence()
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `the prompts adapter brings exactly one Floodgate adapter even when both are requested`(gradleVersion: String) {
        for (extra in listOf("", ", \"floodgate\"")) {
            fixture(
                header("BUKKIT") + """
                tasks.withType<JavaCompile>().configureEach { options.release = 21 }
                dependencies { compileOnly("io.papermc.paper:paper-api:$paperApi") }
                sculk {
                    mainClass = "com.example.hud.HudPlugin"
                    modules("prompts-floodgate"$extra)
                }
                """,
                bukkitMain,
            )
            val result = runner(gradleVersion, "sculkDoctor").build()
            assertTrue(result.task(":sculkDoctor")?.outcome in setOf(TaskOutcome.SUCCESS, TaskOutcome.UP_TO_DATE), result.output)
            val yml = jarText("plugin.yml")
            assertFalse(yml.contains("floodgate"), yml)
            assertTrue(yml.contains("studio.sculk:sculk-prompts:"), yml)
            ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toList()
                assertEquals(1, names.count { it == "studio/sculk/floodgate/FloodgateAdapter.class" })
                assertEquals(1, names.count { it == "studio/sculk/prompt/floodgate/BedrockFormSurface.class" })
            }
        }
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a Paper plugin gets a generated loader instead of a libraries list`(gradleVersion: String) {
        fixture(
            header("PAPER") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
            }

            sculk {
                mainClass = "com.example.hud.HudPlugin"
                pluginDescription = "A HUD: with \"quotes\""
                modules("paper", "config")
                pluginDependency("LuckPerms") {
                    required = false
                    load = LoadOrder.AFTER
                }
            }
            """,
            bukkitMain,
        )
        buildTwice(gradleVersion)

        val yml = jarText("paper-plugin.yml")
        assertTrue(yml.contains("loader: \"com.example.hud.SculkLibraryLoader\""), yml)
        assertTrue(yml.contains("description: \"A HUD: with \\\"quotes\\\"\""), yml)
        assertTrue(
            yml.contains(
                "dependencies:\n  server:\n    \"LuckPerms\":\n      load: AFTER\n      required: false\n      join-classpath: true",
            ),
            yml,
        )
        assertFalse(yml.contains("libraries"), yml)

        val loader = projectDir.resolve("build/generated/sculk/loader/com/example/hud/SculkLibraryLoader.java").readText()
        assertTrue(loader.contains("\"studio.sculk:sculk-config:$sculkVersion\","), loader)
        assertTrue(loader.contains("MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR"), loader)
        val entries = jarEntries()
        assertTrue("com/example/hud/SculkLibraryLoader.class" in entries)
        assertFalse("plugin.yml" in entries)
        assertFalse(entries.any { it.startsWith("studio/sculk/") || it.startsWith("kotlin/") })
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a Velocity plugin shades Sculk and Kotlin relocated under its own package`(gradleVersion: String) {
        fixture(
            header("VELOCITY") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 25 }

            dependencies {
                compileOnly("com.velocitypowered:velocity-api:$velocityApi")
            }

            sculk {
                pluginName = "Network Hub"
                mainClass = "com.example.hub.Hub"
                modules("velocity")
                pluginDependency("luckperms") { required = false }
            }
            """,
            "com/example/hub/Hub.java" to """
                package com.example.hub;

                public final class Hub {
                    public String name() {
                        return studio.sculk.SculkResult.class.getName();
                    }
                }
            """,
        )
        buildTwice(gradleVersion)

        val json = jarText("velocity-plugin.json")
        assertTrue(json.contains("\"id\": \"network-hub\""), json)
        assertTrue(json.contains("\"main\": \"com.example.hub.Hub\""), json)
        assertTrue(json.contains("{\"id\": \"luckperms\", \"optional\": true}"), json)

        val entries = jarEntries()
        assertTrue("com/example/hub/Hub.class" in entries)
        assertTrue("com/example/hub/libs/sculk/SculkResult.class" in entries, entries.filter { it.contains("SculkResult") }.toString())
        assertTrue("com/example/hub/libs/kotlin/Unit.class" in entries)
        assertTrue(entries.any { it.startsWith("com/example/hub/libs/kotlinx/coroutines/") })
        assertFalse(entries.any { it.startsWith("studio/") || it.startsWith("kotlin/") || it.startsWith("kotlinx/") })
        assertFalse(entries.any { it.startsWith("com/velocitypowered/") })
        val dead = listOf("DebugProbesKt.bin", "META-INF/proguard/", "META-INF/com.android.tools/")
        assertFalse(entries.any { entry -> dead.any(entry::startsWith) }, entries.toString())
        assertFalse(entries.any { "/testing/" in it }, entries.filter { "/testing/" in it }.toString())
        assertOneSculkLicence()
    }

    /** The finished jar carries Sculk's licence once, word for word, however many modules brought it. */
    private fun assertOneSculkLicence() {
        ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { zip ->
            val texts = zip.entries().asSequence().filter { "sculk-studio" in it.name }
                .map { zip.getInputStream(it).readBytes().decodeToString().trim() }.toList()
            assertEquals(listOf(File(System.getProperty("sculk.licence")).readText().trim()), texts)
        }
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a plugin that runs one of Sculk's fakes keeps them`(gradleVersion: String) {
        fixture(
            header("VELOCITY") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 25 }

            dependencies {
                compileOnly("com.velocitypowered:velocity-api:$velocityApi")
            }

            sculk {
                mainClass = "com.example.hub.Hub"
                modules("velocity")
            }
            """,
            "com/example/hub/Hub.java" to """
                package com.example.hub;

                public final class Hub {
                    public String name() {
                        return studio.sculk.testing.Faults.class.getName();
                    }
                }
            """,
        )
        buildTwice(gradleVersion)
        assertTrue("com/example/hub/libs/sculk/testing/Faults.class" in jarEntries())
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `every shaded library's licence is in the jar once, also where two share a path`(gradleVersion: String) {
        val libraries = mapOf("one" to "Licence of one", "two" to "Licence of two", "three" to "Licence of one")
        libraries.forEach { (name, licence) ->
            ZipOutputStream(projectDir.resolve("$name.jar").outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("META-INF/LICENSE"))
                zip.write("$licence\n".toByteArray())
            }
        }
        fixture(
            header("VELOCITY") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 25 }

            dependencies {
                compileOnly("com.velocitypowered:velocity-api:$velocityApi")
                implementation(files("one.jar", "two.jar", "three.jar"))
            }

            sculk {
                mainClass = "com.example.hub.Hub"
                modules("velocity")
            }
            """,
            "com/example/hub/Hub.java" to "package com.example.hub;\n\npublic final class Hub { }",
        )
        runner(gradleVersion, "build").build()
        val merged = jarText("META-INF/LICENSE")
        listOf("Licence of one", "Licence of two").forEach { assertEquals(2, merged.split(it).size, merged) }
        assertOneSculkLicence()
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `minimize leaves out unreached Sculk classes and keeps Kotlin, modules that load by name and integration adapters`(
        gradleVersion: String,
        reporter: TestReporter,
    ) {
        fixture(
            header("VELOCITY") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 25 }

            dependencies {
                compileOnly("com.velocitypowered:velocity-api:$velocityApi")
            }

            sculk {
                mainClass = "com.example.hub.Hub"
                modules("velocity", "luckperms")
                if (providers.gradleProperty("minimize").isPresent) minimize()
            }
            """,
            "com/example/hub/Hub.java" to """
                package com.example.hub;

                public final class Hub {
                    public String name() {
                        return studio.sculk.SculkResult.class.getName();
                    }

                    public boolean permissions() {
                        return studio.sculk.luckperms.LuckPermsKt.luckPerms() instanceof studio.sculk.SculkResult.Success;
                    }
                }
            """,
        )
        val jar = projectDir.resolve("build/libs/fixture-1.0.jar")
        runner(gradleVersion, "build").build()
        val whole = jar.length()
        val wholeEntries = jarEntries()
        val first = runner(gradleVersion, "build", "-Pminimize").build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":sculkDoctor")?.outcome, first.output)
        reporter.publishEntry("jar bytes", "$whole whole, ${jar.length()} minimised")

        val entries = jarEntries()
        assertTrue(jar.length() < whole, "$whole -> ${jar.length()}")
        assertTrue("com/example/hub/libs/sculk/SculkResult.class" in entries)
        // Nothing the plugin uses reaches sculk-velocity; the standard library's platform classes are loaded by name.
        assertTrue(wholeEntries.any { it.startsWith("com/example/hub/libs/sculk/velocity/") })
        assertFalse(entries.any { it.startsWith("com/example/hub/libs/sculk/velocity/") })
        assertTrue("com/example/hub/libs/kotlin/internal/jdk8/JDK8PlatformImplementations.class" in entries)
        assertTrue("com/example/hub/libs/kotlin/random/jdk8/PlatformThreadLocalRandom.class" in entries)
        // sculk-core loads integration adapters by name, so all of it ships.
        val integration = "com/example/hub/libs/sculk/integration/"
        assertEquals(wholeEntries.filter { it.startsWith(integration) }, entries.filter { it.startsWith(integration) })
        // The LuckPerms adapter is named only in a string sculk-core loads.
        assertTrue("com/example/hub/libs/sculk/luckperms/LuckPermsAdapter.class" in entries, entries.toString())
        assertTrue(runner(gradleVersion, "build", "-Pminimize").build().output.contains("Reusing configuration cache"))
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a Velocity plugin on the shared runtime ships only its own classes and what the runtime lacks`(gradleVersion: String) {
        fixture(
            header("VELOCITY") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 25 }

            dependencies {
                compileOnly("com.velocitypowered:velocity-api:$velocityApi")
            }

            sculk {
                pluginName = "Lobby"
                mainClass = "com.example.lobby.Lobby"
                packaging = studio.sculk.tooling.Packaging.VELOCITY_RUNTIME
                modules("velocity", "config", "luckperms")
            }

            tasks.register("printRuntimePlugin") {
                val runtimePlugin: FileCollection = configurations["sculkVelocityRuntimePlugin"]
                doLast { println("runtime plugin: " + runtimePlugin.files.joinToString { it.name }) }
            }
            """,
            "com/example/lobby/Lobby.java" to """
                package com.example.lobby;

                public final class Lobby {
                    public String names() {
                        return studio.sculk.velocity.SculkVelocity.class.getName() + kotlin.Unit.class.getName()
                            + studio.sculk.discord.DiscordBot.class.getName();
                    }
                }
            """,
        )
        buildTwice(gradleVersion)

        val json = jarText("velocity-plugin.json")
        assertTrue(json.contains("{\"id\": \"sculk\", \"optional\": false}"), json)
        assertEquals("sculk=$sculkVersion\n", jarText("META-INF/sculk/velocity-runtime.properties"))

        val entries = jarEntries()
        assertTrue("com/example/lobby/Lobby.class" in entries)
        assertTrue("META-INF/sculk/sculk-luckperms.properties" in entries, entries.filter { it.startsWith("META-INF/sculk/") }.toString())
        assertTrue(entries.any { it.startsWith("studio/sculk/luckperms/") }, "the integration the runtime lacks is shaded, unrelocated")
        val carried =
            listOf("kotlin/", "kotlinx/", "studio/sculk/velocity/", "studio/sculk/config/", "META-INF/sculk/sculk-core.properties")
        carried.forEach { prefix -> assertFalse(entries.any { it.startsWith(prefix) }, "$prefix is the runtime's") }
        assertFalse(entries.any { it.startsWith("com/example/lobby/libs/") }, "nothing is relocated")

        val runtime = runner(gradleVersion, "printRuntimePlugin").build()
        // A snapshot resolves to its timestamped version.
        assertTrue(Regex("runtime plugin: sculk-velocity-runtime-[^ ,]+-plugin\\.jar\\s").containsMatchIn(runtime.output), runtime.output)

        val script = projectDir.resolve("build.gradle.kts")
        script.appendText("\nsculk { pluginDependency(\"sculk\"); pluginDependency(\"other\") { required = false } }\n")
        runner(gradleVersion, "shadowJar").build()
        val explicit = jarText("velocity-plugin.json")
        assertEquals(1, Regex("\"id\": \"sculk\"").findAll(explicit).count(), explicit)
        assertTrue(explicit.contains("{\"id\": \"sculk\", \"optional\": false}"), explicit)
        assertTrue(explicit.contains("{\"id\": \"other\", \"optional\": true}"), explicit)

        script.appendText("sculk { pluginDependency(\"sculk\") { required = false } }\n")
        val failed = runner(gradleVersion, "generateSculkMetadata").buildAndFail()
        assertEquals(TaskOutcome.FAILED, failed.task(":generateSculkMetadata")?.outcome, failed.output)
        assertTrue(failed.output.contains("VELOCITY_RUNTIME requires the sculk plugin"), failed.output)
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `the Doctor fails a build that compiles against a Sculk module nothing loads`(gradleVersion: String) {
        fixture(
            header("BUKKIT") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
                compileOnly("studio.sculk:sculk-config")
            }

            sculk {
                mainClass = "com.example.hud.HudPlugin"
                modules("paper")
            }
            """,
            bukkitMain,
        )
        val result = runner(gradleVersion, "build").buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":sculkDoctor")?.outcome, result.output)
        assertTrue(result.output.contains("SD003 missing-runtime-entry: The plugin compiles against sculk-config"), result.output)
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a block that cannot describe a plugin fails with every problem at once`(gradleVersion: String) {
        fixture(
            header("VELOCITY") + """
            sculk {
                mainClass = "not a class"
                modules("paper", "nope")
            }
            """,
        )
        val result = runner(gradleVersion, "generateSculkMetadata").buildAndFail()
        assertTrue(result.output.contains("sculk-paper runs on Paper, not on a Velocity proxy."), result.output)
        assertTrue(result.output.contains("There is no Sculk module named 'sculk-nope'."), result.output)
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `the Paper loader selects both classified jars and leaves the main jar out`(gradleVersion: String) {
        val base = "repo/com/example/variants/1/variants-1"
        write(
            "$base.pom",
            """
            <project><modelVersion>4.0.0</modelVersion><groupId>com.example</groupId>
            <artifactId>variants</artifactId><version>1</version></project>
            """,
        )
        val variants =
            mapOf("" to TempDir::class.java, "-linux-x86_64" to MethodSource::class.java, "-win" to ParameterizedTest::class.java)
        variants.forEach { (suffix, type) ->
            val entry = type.name.replace('.', '/') + ".class"
            ZipOutputStream(projectDir.resolve("$base$suffix.jar").outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry(entry))
                checkNotNull(type.getResourceAsStream("/$entry")).use { it.copyTo(zip) }
            }
        }
        fixture(
            header("PAPER") + """
            repositories { maven { url = uri("repo") }; maven("$repository") }
            dependencies {
                sculkLibrary("com.example:variants:1:linux-x86_64")
                sculkLibrary("com.example:variants:1:win")
            }
            sculk { mainClass = "com.example.Hud" }
            """,
        )
        runner(gradleVersion, "generateSculkLoader").build()
        val text = projectDir.resolve("build/generated/sculk/loader/com/example/SculkLibraryLoader.java").readText()
        val selected = Regex("com.example:variants:jar:([^:]+):1").findAll(text).map { it.groupValues[1] }.toList()
        assertFalse(text.contains("com.example:variants:1"), text)
        assertEquals(listOf("linux-x86_64", "win"), selected.sorted(), text)
        selected.forEach { classifier ->
            val expected = variants.getValue("-$classifier").name.replace('.', '/') + ".class"
            ZipFile(projectDir.resolve("$base-$classifier.jar")).use { assertTrue(it.getEntry(expected) != null, expected) }
        }
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a Bukkit-style plugin refuses libraries its plugin yml cannot load from Central`(gradleVersion: String) {
        fixture(
            header("BUKKIT") + """
            dependencies {
                sculkLibrary(files("libs/extra.jar"))
            }

            sculk {
                mainClass = "com.example.hud.HudPlugin"
                libraryRepository("codemc", "https://repo.codemc.io/repository/maven-releases/")
            }
            """,
        )
        write("libs/extra.jar", "")
        val result = runner(gradleVersion, "generateSculkMetadata").buildAndFail()
        assertTrue(result.output.contains("extra.jar is not a Maven artifact, so the server cannot download it"), result.output)
        assertTrue(result.output.contains("libraryRepository has no effect on a BUKKIT plugin"), result.output)
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `parallel subprojects refresh the root instructions once and reject conflicting versions`(gradleVersion: String) {
        fixture("")
        projectDir.resolve("settings.gradle.kts").appendText("include(\"paper\", \"velocity\")\n")
        for (module in listOf("paper", "velocity")) {
            write("$module/build.gradle.kts", header(module.uppercase()))
        }
        val begin = "<!-- BEGIN:sculk-agent-rules -->"
        val end = "<!-- END:sculk-agent-rules -->"
        write("AGENTS.md", "Team start\n$begin\nold\n$end\nTeam end")
        fun refresh() = runner(gradleVersion, "sculkAgentFiles", "--parallel", "--max-workers=2")
        val result = refresh().build()
        assertEquals(1, result.tasks.count { it.path.endsWith(":sculkAgentFiles") && it.outcome == TaskOutcome.SUCCESS }, result.output)
        val text = projectDir.resolve("AGENTS.md").readText()
        assertTrue(text.startsWith("Team start\n$begin") && text.endsWith("$end\nTeam end\n"), text)
        assertEquals(1, text.split(begin).size - 1)
        assertTrue(sculkVersion in text, text)

        projectDir.resolve("velocity/build.gradle.kts").appendText("sculk { sculkVersion = \"6.0.0-other\" }\n")
        val conflict = refresh().buildAndFail()
        assertTrue(conflict.output.contains("Conflicting Sculk versions"), conflict.output)
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `the translation check fails check on a missing key and a dropped placeholder, naming file, key and fix`(gradleVersion: String) {
        fixture(
            header("BUKKIT") + """
            sculk {
                mainClass = "com.example.hud.HudPlugin"
                translations { style("brand") }
            }
            """,
        )
        write(
            "src/main/resources/lang/messages_en.properties",
            "shop.bought=You bought <item> for <price>.\ncoins.one=<count> coin\ncoins.other=<count> coins",
        )
        write("src/main/resources/lang/messages_de.properties", "shop.bought=<brand>Du hast <item> gekauft.")
        val result = runner(gradleVersion, "check", "-x", "sculkDoctor").buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":sculkTranslations")?.outcome, result.output)
        assertTrue(result.output.contains("src/main/resources/lang/messages_de.properties: coins: is missing"), result.output)
        assertTrue(result.output.contains("messages_de.properties: shop.bought: leaves out <price>"), result.output)
        assertTrue(result.output.contains("Use the same placeholders as the en text."), result.output)

        write(
            "src/main/resources/lang/messages_de.properties",
            "shop.bought=<brand>Du hast <item> für <price> gekauft.\ncoins.one=eine Münze\ncoins.other=<count> Münzen",
        )
        val fixed = runner(gradleVersion, "sculkTranslations").build()
        assertEquals(TaskOutcome.SUCCESS, fixed.task(":sculkTranslations")?.outcome, fixed.output)
        assertTrue(projectDir.resolve("build/reports/sculk/translations.txt").readText().startsWith("Sculk translations: 0 errors"))
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `bStats is shaded relocated into the plugin's package and started by the generated class`(gradleVersion: String) {
        fixture(
            header("BUKKIT") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
            }

            sculk {
                mainClass = "com.example.hud.HudPlugin"
                modules("paper")
                metrics { bstats(12345) }
            }
            """,
            "com/example/hud/HudPlugin.java" to """
                package com.example.hud;

                public final class HudPlugin extends org.bukkit.plugin.java.JavaPlugin {
                    @Override
                    public void onEnable() {
                        SculkMetrics.start(this);
                    }
                }
            """,
        )
        buildTwice(gradleVersion)

        val source = projectDir.resolve("build/generated/sculk/metrics/com/example/hud/SculkMetrics.java").readText()
        assertTrue(source.contains("public static final int SERVICE_ID = 12345;"), source)
        val entries = jarEntries()
        assertTrue("com/example/hud/SculkMetrics.class" in entries)
        assertTrue("com/example/hud/libs/bstats/bukkit/Metrics.class" in entries, entries.filter { it.contains("bstats") }.toString())
        assertTrue(entries.any { it.startsWith("com/example/hud/libs/bstats/MetricsBase") })
        assertFalse(entries.any { it.startsWith("org/bstats/") })
        val metrics = ZipFile(projectDir.resolve("build/libs/fixture-1.0.jar")).use { zip ->
            zip.getInputStream(zip.getEntry("com/example/hud/SculkMetrics.class")).readBytes().toString(Charsets.ISO_8859_1)
        }
        assertTrue(metrics.contains("com/example/hud/libs/bstats/bukkit/Metrics"), "the generated class calls the relocated client")
        assertFalse(jarText("plugin.yml").contains("bstats"), "bStats is shaded, never loaded")
        val notice = jarText("META-INF/LICENSE-bstats.txt")
        assertTrue(notice.contains("Bastian Oppermann") && notice.contains("Permission is hereby granted"), notice)
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `the run tasks with their development arguments fit the configuration cache`(gradleVersion: String) {
        fixture(
            header("BUKKIT") + """
            sculk {
                mainClass = "com.example.hud.HudPlugin"
                dev { developmentChecks = true }
            }
            """,
        )
        val result = runner(gradleVersion, "runServer", "runFolia", "runVelocity", "--dry-run").build()
        assertTrue(result.output.contains("Configuration cache entry stored"), result.output)
        assertTrue(result.output.contains(":runServer SKIPPED"), result.output)
    }

    @ParameterizedTest
    @MethodSource("gradleVersions")
    fun `a Paper plugin builds with Isolated Projects on`(gradleVersion: String) {
        fixture(
            header("PAPER") + """
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
            }

            sculk {
                mainClass = "com.example.hud.HudPlugin"
                modules("paper", "luckperms")
            }
            """,
            bukkitMain,
        )
        val result = runner(gradleVersion, "build", "-Dorg.gradle.unsafe.isolated-projects=true").build()
        assertTrue(result.output.contains("Isolated Projects is an incubating feature"), result.output)
        assertEquals(TaskOutcome.SUCCESS, result.task(":sculkDoctor")?.outcome, result.output)
    }

    companion object {
        @JvmStatic
        fun gradleVersions(): List<String> = System.getProperty("sculk.gradleVersions").split(',')
    }
}
