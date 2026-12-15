package studio.sculk.gradle

import com.sun.net.httpserver.HttpServer
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Publishes a small plugin to Modrinth and Hangar stand-ins on a loopback HTTP server: nothing in this test talks to
 * the real services. Runs on the wrapper's Gradle with the configuration cache.
 */
class PublishFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    private val sculkVersion = System.getProperty("sculk.version")
    private val repository = System.getProperty("sculk.repository")
    private val paperApi = System.getProperty("sculk.paperApi")
    private val gradleVersion = System.getProperty("sculk.gradleVersions").split(',').last()

    private class Received(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private val received = CopyOnWriteArrayList<Received>()
    private lateinit var server: HttpServer
    private val api get() = "http://127.0.0.1:${server.address.port}"

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.ISO_8859_1)
            val headers = exchange.requestHeaders.entries.associate { (key, values) -> key.lowercase() to values.joinToString(",") }
            received += Received(exchange.requestMethod, exchange.requestURI.toString(), headers, body)
            val path = exchange.requestURI.path
            val (status, reply) = when {
                path == "/modrinth/version" -> 200 to """{"id":"AbCd1234","version_number":"1.0"}"""
                path == "/hangar/authenticate" -> 200 to """{"token":"session-jwt","expiresIn":60000}"""
                path.startsWith("/hangar/projects/") -> 200 to """{"url":"https://hangar.example/Example/versions/1.0"}"""
                else -> 404 to """{"error":"not found"}"""
            }
            val bytes = reply.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    private fun write(path: String, text: String) {
        val file = projectDir.resolve(path)
        file.parentFile.mkdirs()
        file.writeText(text.trimIndent() + "\n")
    }

    private fun fixture(extraProperties: String = "", release: String = "") {
        write("gradle.properties", "org.gradle.jvmargs=-Xmx768m\norg.gradle.daemon.idletimeout=120000\n$extraProperties")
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
            rootProject.name = "example"
            """,
        )
        write(
            "build.gradle.kts",
            """
            import studio.sculk.tooling.PluginFlavour
            import studio.sculk.tooling.publish.ReleaseChannel

            plugins {
                id("studio.sculk") version "$sculkVersion"
            }

            version = "1.0"
            tasks.withType<JavaCompile>().configureEach { options.release = 21 }

            dependencies {
                compileOnly("io.papermc.paper:paper-api:$paperApi")
            }

            sculk {
                flavour = PluginFlavour.PAPER
                pluginName = "Example"
                mainClass = "com.example.ExamplePlugin"
                foliaSupported = true
                modules("paper")
                $release
                publish {
                    channel = ReleaseChannel.BETA
                    changelog = layout.projectDirectory.file("CHANGELOG.md")
                    modrinth {
                        projectId = "example"
                        apiUrl = "$api/modrinth"
                    }
                    hangar {
                        projectId = "Example"
                        apiUrl = "$api/hangar"
                    }
                }
            }
            """,
        )
        write("CHANGELOG.md", "- Says hello.")
        write(
            "src/main/java/com/example/ExamplePlugin.java",
            """
            package com.example;

            public final class ExamplePlugin extends org.bukkit.plugin.java.JavaPlugin {}
            """,
        )
    }

    private fun runner(vararg arguments: String) = GradleRunner.create()
        .withGradleVersion(gradleVersion)
        .withTestKitDir(File(System.getProperty("sculk.testKitDir")))
        .withProjectDir(projectDir)
        .withArguments(*arguments, "--configuration-cache", "--stacktrace")

    @Test
    fun `a dry run reports both uploads, needs no token and sends nothing`() {
        fixture(release = "doctor { requireStrings(\"missing-marker\") }")
        val result = runner("sculkPublish", "-Psculk.publish.dryRun=true").build()
        assertTrue(result.output.contains("Dry run: would upload example-1.0.jar to Modrinth project example"), result.output)
        assertTrue(result.output.contains("Dry run: would upload example-1.0.jar to Hangar project Example"), result.output)
        val modrinth = projectDir.resolve("build/reports/sculk/publish-modrinth.json").readText()
        assertTrue(modrinth.contains("\"version_type\":\"beta\""), modrinth)
        assertTrue(modrinth.contains("\"loaders\":[\"paper\",\"folia\"]"), modrinth)
        assertTrue(modrinth.contains("\"game_versions\":[\"1.21.4\","), modrinth)
        assertTrue(modrinth.contains("\"changelog\":\"- Says hello.\\n\""), modrinth)
        val hangar = projectDir.resolve("build/reports/sculk/publish-hangar.json").readText()
        assertTrue(hangar.contains("\"channel\":\"Beta\""), hangar)
        assertTrue(hangar.contains("\"platformDependencies\":{\"PAPER\":[\"1.21.4\","), hangar)
        assertEquals(emptyList<String>(), received.map { it.path })
    }

    @Test
    fun `every upload waits for the jar assertions and the probe before contacting either service`() {
        val failures = mapOf(
            "sculkDoctor" to "requireStrings(\"missing-marker\")",
            "sculkProbe" to "probe(\"com.example.BrokenProbe\")",
        )
        write(
            "src/main/java/com/example/BrokenProbe.java",
            """
            package com.example;
            public final class BrokenProbe {
                public static void run() { throw new IllegalStateException("broken release"); }
            }
            """,
        )
        for ((validator, check) in failures) {
            fixture(release = "doctor { $check }")
            val tasks = listOf("publishModrinth", "publishHangar", "sculkPublish", "sculkPublish")
            for ((index, task) in tasks.withIndex()) {
                val result = runner(task, "-Pmodrinth.token=mrp_secret", "-Phangar.token=hangar-key").buildAndFail()
                val detail = "$task with $validator: ${received.map { it.path }}\n${result.output}"
                if (index == tasks.lastIndex) assertTrue(result.output.contains("Reusing configuration cache"), detail)
                assertEquals(TaskOutcome.FAILED, result.task(":$validator")?.outcome, detail)
                assertTrue(received.isEmpty(), detail)
                assertTrue(result.tasks.none { it.path == ":publishModrinth" || it.path == ":publishHangar" }, detail)
            }
        }
    }

    @Test
    fun `Modrinth gets the jar and its metadata with the token from a Gradle property`() {
        fixture(release = "obfuscate()")
        val result = runner("publishModrinth", "-Pmodrinth.token=mrp_secret").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":sculkObfuscate")?.outcome, result.output)
        assertEquals(TaskOutcome.SUCCESS, result.task(":sculkDoctor")?.outcome, result.output)
        assertTrue(result.output.contains("Published 1.0 to Modrinth: AbCd1234"), result.output)
        val upload = received.single()
        val checked = projectDir.resolve("build/libs/example-1.0.jar").readBytes()
        assertTrue(upload.body.contains(checked.toString(Charsets.ISO_8859_1)))
        assertEquals("POST", upload.method)
        assertEquals("/modrinth/version", upload.path)
        assertEquals("mrp_secret", upload.headers["authorization"])
        assertTrue(upload.headers.getValue("user-agent").startsWith("sculk-gradle-plugin/"), upload.headers.toString())
        assertTrue(upload.body.contains("name=\"data\""), upload.body.take(400))
        assertTrue(upload.body.contains("\"project_id\":\"example\""), upload.body.take(800))
        assertTrue(upload.body.contains("name=\"file\"; filename=\"example-1.0.jar\""), upload.body.take(800))
        assertFalse(result.output.contains("mrp_secret"), "the token is never printed")
    }

    @Test
    fun `Hangar exchanges the API key from the environment for a session and uploads with it`() {
        fixture()
        val result = runner("publishHangar").withEnvironment(System.getenv() + ("HANGAR_TOKEN" to "hangar-key")).build()
        assertTrue(result.output.contains("Published 1.0 to Hangar: https://hangar.example/Example/versions/1.0"), result.output)
        val (authenticate, upload) = received.toList()
        assertEquals("/hangar/authenticate?apiKey=hangar-key", authenticate.path)
        assertEquals("/hangar/projects/Example/upload", upload.path)
        assertEquals("session-jwt", upload.headers["authorization"])
        assertTrue(upload.body.contains("name=\"versionUpload\""), upload.body.take(400))
        assertTrue(upload.body.contains("name=\"files\"; filename=\"example-1.0.jar\""), upload.body.take(800))
    }

    @Test
    fun `a token committed in gradle properties stops the upload before anything is sent`() {
        fixture(extraProperties = "modrinth.token=mrp_committed")
        val result = runner("publishModrinth").buildAndFail()
        assertTrue(result.output.contains("The Modrinth token is written in gradle.properties"), result.output)
        assertFalse(result.output.contains("mrp_committed"), "the token is never printed")
        assertEquals(emptyList<String>(), received.map { it.path })
    }

    @Test
    fun `a refused upload fails the build with the service's answer`() {
        fixture()
        write("build.gradle.kts", projectDir.resolve("build.gradle.kts").readText().replace("$api/modrinth", "$api/missing"))
        val result = runner("publishModrinth", "-Pmodrinth.token=mrp_secret").buildAndFail()
        assertTrue(result.output.contains("Modrinth refused the upload (HTTP 404)"), result.output)
    }
}
