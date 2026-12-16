package studio.sculk.maven

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.w3c.dom.Element
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Builds small plugins the way a Maven author would: the plugin and every Sculk module come from the
 * repository this checkout published into, everything else from Central and Paper's repository, on every
 * pinned Maven release.
 */
class SculkMavenPluginFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private class Result(val exitCode: Int, val output: String) {
        val success: Boolean get() = exitCode == 0
    }

    private fun mvn(maven: String, vararg arguments: String): Result {
        val command = listOf(
            maven,
            "--batch-mode",
            "--no-transfer-progress",
            "--update-snapshots",
            "-Dmaven.repo.local=$localRepository",
        ) + arguments
        val process = ProcessBuilder(command).directory(projectDir).redirectErrorStream(true).apply {
            environment()["JAVA_HOME"] = System.getProperty("java.home")
            environment().remove("MAVEN_OPTS")
            environment().remove("MAVEN_ARGS")
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(MAVEN_TIMEOUT_MINUTES, TimeUnit.MINUTES)) { "Maven did not finish:\n$output" }
        return Result(process.exitValue(), output)
    }

    private fun build(maven: String, vararg arguments: String): String {
        val result = mvn(maven, *arguments)
        assertTrue(result.success, result.output)
        return result.output
    }

    private fun write(path: String, text: String) = projectDir.resolve(path).apply {
        parentFile.mkdirs()
    }.writeText(text.trimIndent() + "\n")

    private fun pom(dependencies: String, configuration: String, release: Int = 21, extraPlugins: String = "") {
        write(
            "pom.xml",
            """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
                <modelVersion>4.0.0</modelVersion>
                <groupId>com.example</groupId>
                <artifactId>fixture</artifactId>
                <version>1.0</version>
                <properties>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                    <maven.compiler.release>$release</maven.compiler.release>
                </properties>
                <repositories>
                    <repository>
                        <id>sculk-test</id>
                        <url>$repository</url>
                        <snapshots><enabled>true</enabled></snapshots>
                    </repository>
                    <repository>
                        <id>papermc</id>
                        <url>https://repo.papermc.io/repository/maven-public/</url>
                        <snapshots><enabled>true</enabled></snapshots>
                    </repository>
                </repositories>
                <pluginRepositories>
                    <pluginRepository>
                        <id>sculk-test</id>
                        <url>$repository</url>
                        <snapshots><enabled>true</enabled></snapshots>
                    </pluginRepository>
                </pluginRepositories>
                <dependencyManagement>
                    <dependencies>
                        <dependency>
                            <groupId>studio.sculk</groupId>
                            <artifactId>sculk-bom</artifactId>
                            <version>$sculkVersion</version>
                            <type>pom</type>
                            <scope>import</scope>
                        </dependency>
                    </dependencies>
                </dependencyManagement>
                <dependencies>
            $dependencies
                </dependencies>
                <build>
                    <plugins>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId>
                            <artifactId>maven-resources-plugin</artifactId>
                            <version>3.5.0</version>
                        </plugin>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId>
                            <artifactId>maven-compiler-plugin</artifactId>
                            <version>3.15.0</version>
                        </plugin>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId>
                            <artifactId>maven-surefire-plugin</artifactId>
                            <version>3.6.1</version>
                        </plugin>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId>
                            <artifactId>maven-jar-plugin</artifactId>
                            <version>3.5.0</version>
                        </plugin>
                        <plugin>
                            <groupId>studio.sculk</groupId>
                            <artifactId>sculk-maven-plugin</artifactId>
                            <version>$sculkVersion</version>
                            <executions>
                                <execution>
                                    <goals>
                                        <goal>metadata</goal>
                                        <goal>doctor</goal>
                                    </goals>
                                </execution>
                            </executions>
                            <configuration>
            $configuration
                            </configuration>
                        </plugin>
            $extraPlugins
                    </plugins>
                </build>
            </project>
            """,
        )
    }

    private fun dependency(artifact: String, scope: String? = null, group: String = "studio.sculk", version: String? = null) = buildString {
        append("<dependency><groupId>$group</groupId><artifactId>$artifact</artifactId>")
        version?.let { append("<version>$it</version>") }
        scope?.let { append("<scope>$it</scope>") }
        append("</dependency>")
    }

    private val paperApi = dependency("paper-api", "provided", "io.papermc.paper", System.getProperty("sculk.paperApi"))

    private val bukkitMain = """
        package com.example.hud;

        public final class HudPlugin extends org.bukkit.plugin.java.JavaPlugin {
            @Override
            public void onEnable() {
                getLogger().info(studio.sculk.SculkResult.class.getName());
            }
        }
    """

    /** Asks the plugin for its maven-shade-plugin configuration, then builds with exactly that pasted in. */
    private fun buildWithPrintedShadeConfiguration(maven: String, write: (String) -> Unit): String {
        write("")
        build(maven, "sculk:relocations")
        val printed = projectDir.resolve("target/sculk/maven-shade-plugin.xml").readText()
        write(if (printed.startsWith("<plugin>")) printed else "")
        return printed
    }

    private fun jar(): File = projectDir.resolve("target/fixture-1.0.jar")

    private fun jarEntries(): Set<String> = ZipFile(jar()).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }

    private fun jarText(entry: String): String = ZipFile(jar()).use { zip ->
        zip.getInputStream(zip.getEntry(entry) ?: error("$entry is not in the jar")).readBytes().toString(Charsets.UTF_8)
    }

    /** Sculk's licence is in the jar once, word for word, however many modules brought it, and no test fake is. */
    private fun assertShipsWithoutFakesAndWithSculksLicence() = ZipFile(jar()).use { zip ->
        val fakes = zip.entries().asSequence().map { it.name }.filter { "/testing/" in it }.toList()
        assertTrue(fakes.isEmpty(), fakes.toString())
        val texts = zip.entries().asSequence().filter { "sculk-studio" in it.name }
            .map { zip.getInputStream(it).readBytes().decodeToString().trim() }.toList()
        assertEquals(listOf(File(System.getProperty("sculk.licence")).readText().trim()), texts)
    }

    @ParameterizedTest(name = "Maven {0}")
    @MethodSource("mavens")
    fun `a Bukkit-style plugin lists its libraries in plugin yml and shades the integrations`(maven: Maven) {
        write("src/main/java/com/example/hud/HudPlugin.java", bukkitMain)
        val printed = buildWithPrintedShadeConfiguration(maven.launcher) { shade ->
            pom(
                listOf(
                    paperApi,
                    dependency("sculk-paper"),
                    dependency("sculk-config"),
                    dependency("sculk-luckperms"),
                    dependency("sculk-votifier-paper"),
                ).joinToString("\n"),
                """
                <mainClass>com.example.hud.HudPlugin</mainClass>
                <foliaSupported>true</foliaSupported>
                <authors><author>Daisy</author></authors>
                <pluginDependencies>
                    <pluginDependency><name>LuckPerms</name><required>false</required></pluginDependency>
                    <pluginDependency><name>Votifier</name><required>false</required></pluginDependency>
                </pluginDependencies>
                """,
                extraPlugins = shade,
            )
        }
        assertTrue(printed.contains("<include>studio.sculk:sculk-luckperms</include>"), printed)
        assertFalse(printed.contains("<relocations>"), printed)
        build(maven.launcher, "verify")

        val yml = jarText("plugin.yml")
        assertTrue(yml.contains("name: \"fixture\""), yml)
        assertTrue(yml.contains("main: \"com.example.hud.HudPlugin\""), yml)
        assertTrue(yml.contains("api-version: \"1.21.4\""), yml)
        assertTrue(yml.contains("folia-supported: true"), yml)
        assertTrue(yml.contains("authors:\n  - \"Daisy\""), yml)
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
        assertFalse(entries.any { it == "studio/sculk/SculkResult.class" }, "sculk-core is loaded, not shaded")
        assertFalse(entries.any { it.startsWith("kotlin/") }, "Kotlin is loaded, not shaded")
        assertFalse(entries.any { it.startsWith("net/luckperms/") })
        assertShipsWithoutFakesAndWithSculksLicence()
        assertTrue(projectDir.resolve("target/sculk/doctor.json").readText().contains("\"errors\": 0"))
    }

    @Test
    fun `Bukkit libraries select both classified jars and leave the main jar out`() {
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
        val dependencies = listOf("linux-x86_64", "win").joinToString("\n") {
            dependency("variants", group = "com.example", version = "1")
                .replace("</dependency>", "<classifier>$it</classifier></dependency>")
        }
        pom(dependencies, "<mainClass>com.example.Hud</mainClass>")
        val pom = projectDir.resolve("pom.xml")
        val repo = "<repository><id>variants</id><url>${projectDir.resolve("repo").toURI()}</url></repository>"
        pom.writeText(pom.readText().replace("<repositories>", "<repositories>$repo"))
        build(mavens().first().launcher, "generate-resources")
        val text = projectDir.resolve("target/generated-resources/sculk/plugin.yml").readText()
        val selected = Regex("com.example:variants:jar:([^:]+):1").findAll(text).map { it.groupValues[1] }.toList()
        assertFalse(text.contains("com.example:variants:1"), text)
        assertEquals(listOf("linux-x86_64", "win"), selected.sorted(), text)
        selected.forEach { classifier ->
            val expected = variants.getValue("-$classifier").name.replace('.', '/') + ".class"
            ZipFile(projectDir.resolve("$base-$classifier.jar")).use { assertTrue(it.getEntry(expected) != null, expected) }
        }
    }

    @ParameterizedTest(name = "Maven {0}")
    @MethodSource("mavens")
    fun `switching flavours removes only the previous generated descriptor without cleaning`(maven: Maven) {
        write("src/main/java/com/example/hud/HudPlugin.java", bukkitMain)
        fun assemble(flavour: String) {
            pom(paperApi + dependency("sculk-paper"), "<mainClass>com.example.hud.HudPlugin</mainClass><flavour>$flavour</flavour>")
            build(maven.launcher, "package")
        }
        for (flavour in listOf("BUKKIT", "PAPER", "BUKKIT")) {
            assemble(flavour)
            for (descriptor in listOf("plugin.yml", "paper-plugin.yml")) {
                val expected = (flavour == "PAPER") == (descriptor == "paper-plugin.yml")
                assertEquals(expected, projectDir.resolve("target/classes/$descriptor").exists(), "$flavour output $descriptor")
                assertEquals(expected, descriptor in jarEntries(), "$flavour jar $descriptor")
            }
        }
        write("src/main/resources/plugin.yml", "name: Custom")
        assemble("PAPER")
        assertEquals("name: Custom\n", jarText("plugin.yml"))
        assertTrue("paper-plugin.yml" in jarEntries())

        write("target/classes/paper-plugin.yml", "name: Edited")
        pom(paperApi, "<mainClass>com.example.hud.HudPlugin</mainClass>")
        val conflict = mvn(maven.launcher, "generate-resources")
        assertFalse(conflict.success, conflict.output)
        assertTrue(conflict.output.contains("clean package"), conflict.output)
        assertEquals("name: Edited\n", projectDir.resolve("target/classes/paper-plugin.yml").readText())
    }

    @Test
    fun `Doctor rejects missing jars and directories before reporting success`() {
        write("src/main/java/com/example/hud/HudPlugin.java", bukkitMain)
        pom("$paperApi\n${dependency("sculk-paper")}", "<mainClass>com.example.hud.HudPlugin</mainClass>")
        for (path in listOf("missing.jar", "src")) {
            val file = projectDir.resolve(path)
            val result = mvn(mavens().first().launcher, "verify", "-Dsculk.pluginJar=$file")
            assertFalse(result.success, result.output)
            assertTrue(result.output.contains("There is no plugin jar at $file"), result.output)
            assertFalse(projectDir.resolve("target/sculk/doctor.json").exists())
        }
    }

    @ParameterizedTest(name = "Maven {0}")
    @MethodSource("mavens")
    fun `a Paper plugin gets a generated loader instead of a libraries list`(maven: Maven) {
        write("src/main/java/com/example/hud/HudPlugin.java", bukkitMain)
        val printed = buildWithPrintedShadeConfiguration(maven.launcher) { shade ->
            pom(
                listOf(paperApi, dependency("sculk-paper"), dependency("sculk-config")).joinToString("\n"),
                """
                <flavour>PAPER</flavour>
                <mainClass>com.example.hud.HudPlugin</mainClass>
                <pluginDescription>A HUD: with "quotes"</pluginDescription>
                <pluginDependencies>
                    <pluginDependency><name>LuckPerms</name><required>false</required><load>AFTER</load></pluginDependency>
                </pluginDependencies>
                """,
                extraPlugins = shade,
            )
        }
        assertTrue(printed.contains("Nothing to shade"), printed)
        build(maven.launcher, "verify")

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

        val loader = projectDir.resolve("target/generated-sources/sculk/com/example/hud/SculkLibraryLoader.java").readText()
        assertTrue(loader.contains("\"studio.sculk:sculk-config:$sculkVersion\","), loader)
        assertTrue(loader.contains("MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR"), loader)
        val entries = jarEntries()
        assertTrue("com/example/hud/SculkLibraryLoader.class" in entries)
        assertFalse("plugin.yml" in entries)
        assertFalse(entries.any { it.startsWith("studio/sculk/") || it.startsWith("kotlin/") })
    }

    @ParameterizedTest(name = "Maven {0}")
    @MethodSource("mavens")
    fun `a Velocity plugin shades Sculk and Kotlin relocated under its own package`(maven: Maven) {
        write(
            "src/main/java/com/example/hub/Hub.java",
            """
            package com.example.hub;

            public final class Hub {
                public String name() {
                    return studio.sculk.SculkResult.class.getName();
                }
            }
            """,
        )
        val velocityApi = dependency("velocity-api", "provided", "com.velocitypowered", System.getProperty("sculk.velocityApi"))
        val licensed = listOf("one", "two").onEach { name ->
            val base = "repo/com/example/$name/1/$name-1"
            val pom = "<project><modelVersion>4.0.0</modelVersion><groupId>com.example</groupId>" +
                "<artifactId>$name</artifactId><version>1</version></project>"
            write("$base.pom", pom)
            ZipOutputStream(projectDir.resolve("$base.jar").outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("META-INF/LICENSE"))
                zip.write("Licence of $name\n".toByteArray())
            }
        }.map { dependency(it, group = "com.example", version = "1") }
        val printed = buildWithPrintedShadeConfiguration(maven.launcher) { shade ->
            pom(
                (listOf(velocityApi, dependency("sculk-velocity")) + licensed).joinToString("\n"),
                """
                <flavour>VELOCITY</flavour>
                <pluginName>Network Hub</pluginName>
                <mainClass>com.example.hub.Hub</mainClass>
                <pluginDependencies>
                    <pluginDependency><name>luckperms</name><required>false</required></pluginDependency>
                </pluginDependencies>
                """,
                release = 25,
                extraPlugins = shade,
            )
            val pom = projectDir.resolve("pom.xml")
            val repo = "<repository><id>licensed</id><url>${projectDir.resolve("repo").toURI()}</url></repository>"
            pom.writeText(pom.readText().replace("<repositories>", "<repositories>$repo"))
        }
        assertTrue(printed.contains("<shadedPattern>com.example.hub.libs.kotlin</shadedPattern>"), printed)
        build(maven.launcher, "verify")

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
        assertShipsWithoutFakesAndWithSculksLicence()
        val merged = jarText("META-INF/LICENSE")
        listOf("Licence of one", "Licence of two").forEach { assertEquals(2, merged.split(it).size, merged) }
        assertTrue(projectDir.resolve("target/sculk/doctor.json").readText().contains("\"errors\": 0"))
    }

    @ParameterizedTest(name = "Maven {0}")
    @MethodSource("mavens")
    fun `the Doctor fails a build that compiles against a Sculk module nothing loads`(maven: Maven) {
        write("src/main/java/com/example/hud/HudPlugin.java", bukkitMain)
        pom(
            listOf(paperApi, dependency("sculk-paper"), dependency("sculk-config", "provided")).joinToString("\n"),
            "<mainClass>com.example.hud.HudPlugin</mainClass>",
        )
        val result = mvn(maven.launcher, "verify")
        assertFalse(result.success, result.output)
        assertTrue(result.output.contains("SD003 missing-runtime-entry: The plugin compiles against sculk-config"), result.output)
        assertTrue(result.output.contains("compile scope instead of provided"), result.output)
        assertTrue(projectDir.resolve("target/sculk/doctor.json").readText().contains("\"errors\": 1"))
    }

    @ParameterizedTest(name = "Maven {0}")
    @MethodSource("mavens")
    fun `a configuration that cannot describe a plugin fails with every problem at once`(maven: Maven) {
        pom(
            dependency("sculk-paper"),
            """
            <flavour>VELOCITY</flavour>
            <mainClass>not a class</mainClass>
            """,
        )
        val result = mvn(maven.launcher, "generate-resources")
        assertFalse(result.success, result.output)
        assertTrue(result.output.contains("sculk-paper runs on Paper, not on a Velocity proxy."), result.output)
        assertTrue(result.output.contains("The main class 'not a class' is not a Java class name."), result.output)
    }

    @ParameterizedTest(name = "Maven {0}")
    @MethodSource("mavens")
    fun `a Bukkit-style plugin with extra library repositories fails because plugin yml loads from Central only`(maven: Maven) {
        pom(
            dependency("sculk-paper"),
            """
            <mainClass>com.example.hud.HudPlugin</mainClass>
            <libraryRepositories><codemc>https://repo.codemc.io/repository/maven-releases/</codemc></libraryRepositories>
            """,
        )
        val result = mvn(maven.launcher, "generate-resources")
        assertFalse(result.success, result.output)
        assertTrue(result.output.contains("<libraryRepositories> has no effect on a BUKKIT plugin"), result.output)
    }

    @Test
    fun `the generated descriptor matches the one maven-plugin-plugin writes from the same sources`() {
        val maven = mavens().first { it.version.startsWith("3.10") }
        val mavenApi = System.getProperty("sculk.mavenApi")
        val pluginTools = System.getProperty("sculk.mavenPluginTools")
        val provided = listOf("maven-plugin-api", "maven-core", "maven-model", "maven-artifact").joinToString("\n") {
            dependency(it, "provided", "org.apache.maven", mavenApi)
        }
        write(
            "pom.xml",
            """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
                <modelVersion>4.0.0</modelVersion>
                <groupId>studio.sculk</groupId>
                <artifactId>sculk-maven-plugin</artifactId>
                <version>$sculkVersion</version>
                <packaging>maven-plugin</packaging>
                <properties>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                    <maven.compiler.release>21</maven.compiler.release>
                </properties>
                <repositories>
                    <repository>
                        <id>sculk-test</id>
                        <url>$repository</url>
                        <snapshots><enabled>true</enabled></snapshots>
                    </repository>
                </repositories>
                <dependencies>
                    ${dependency("sculk-tooling-core", version = sculkVersion)}
                    ${dependency("sculk-core", "provided", version = sculkVersion)}
                    ${dependency("maven-plugin-annotations", "provided", "org.apache.maven.plugin-tools", pluginTools)}
                    $provided
                </dependencies>
                <build>
                    <sourceDirectory>${System.getProperty("sculk.sources")}</sourceDirectory>
                    <plugins>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId>
                            <artifactId>maven-resources-plugin</artifactId>
                            <version>3.5.0</version>
                        </plugin>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId>
                            <artifactId>maven-compiler-plugin</artifactId>
                            <version>3.15.0</version>
                        </plugin>
                        <plugin>
                            <groupId>org.apache.maven.plugins</groupId>
                            <artifactId>maven-plugin-plugin</artifactId>
                            <version>$pluginTools</version>
                            <configuration>
                                <goalPrefix>sculk</goalPrefix>
                            </configuration>
                        </plugin>
                    </plugins>
                </build>
            </project>
            """,
        )
        build(maven.launcher, "process-classes")
        val reference = mojos(projectDir.resolve("target/classes/META-INF/maven/plugin.xml").readText())
        val ours =
            mojos(
                ZipFile(File(System.getProperty("sculk.pluginJar"))).use { zip ->
                    zip.getInputStream(zip.getEntry(DESCRIPTOR)).readBytes().toString(Charsets.UTF_8)
                },
            )
        assertEquals(reference.keys, ours.keys)
        reference.forEach { (goal, mojo) -> assertEquals(mojo, ours.getValue(goal), "goal $goal") }
    }

    /** Each goal's wiring as Maven reads it: everything but prose, which the two generators format differently. */
    private fun mojos(xml: String): Map<String, Map<String, String>> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement
        return root.child("mojos").children("mojo").associate { mojo ->
            val facts = sortedMapOf<String, String>()
            listOf(
                "phase",
                "requiresDependencyResolution",
                "implementation",
                "threadSafe",
                "requiresProject",
                "aggregator",
                "instantiationStrategy",
            )
                .forEach { facts[it] = mojo.childOrNull(it)?.textContent.orEmpty() }
            facts["description"] = if (mojo.childOrNull("description")?.textContent.isNullOrBlank()) "missing" else "present"
            mojo.child("parameters").children("parameter").forEach { parameter ->
                val name = parameter.child("name").textContent
                facts["parameter $name"] = listOf("type", "required", "editable").joinToString(" ") { parameter.child(it).textContent } +
                    " described=" + !parameter.childOrNull("description")?.textContent.isNullOrBlank()
            }
            mojo.child("configuration").children(null).forEach { entry ->
                facts["configuration ${entry.tagName}"] =
                    "${entry.getAttribute("implementation")} default=${entry.getAttribute("default-value")} value=${entry.textContent}"
            }
            mojo.child("goal").textContent to facts
        }
    }

    private fun Element.children(name: String?): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().filter { name == null || it.tagName == name }

    private fun Element.childOrNull(name: String): Element? = children(name).firstOrNull()

    private fun Element.child(name: String): Element = childOrNull(name) ?: error("<$tagName> has no <$name>")

    /** A pinned Maven: its version, for test names, and its launcher. */
    class Maven(val version: String, val launcher: String) {
        override fun toString(): String = version
    }

    companion object {
        private const val MAVEN_TIMEOUT_MINUTES = 10L
        private const val DESCRIPTOR = "META-INF/maven/plugin.xml"
        private val sculkVersion: String = System.getProperty("sculk.version")
        private val repository: String = System.getProperty("sculk.repository")
        private val localRepository: String = System.getProperty("sculk.localRepository")

        @JvmStatic
        fun mavens(): List<Maven> = System.getProperty("sculk.mavens").split(',').map { launcher ->
            // .../maven/<version>/apache-maven-<version>/bin/mvn
            Maven(File(launcher).parentFile.parentFile.parentFile.name, launcher)
        }

        // Maven keeps snapshots it resolved earlier; the Sculk ones go so every run reads what was just published.
        @JvmStatic
        @BeforeAll
        fun forgetPublishedSnapshots() {
            File(localRepository).resolve("studio/sculk").deleteRecursively()
        }
    }
}
