import groovy.json.JsonSlurper
import studio.sculk.gradle.serverMatrix
import xyz.jpenilla.runtask.service.DownloadsAPIService
import xyz.jpenilla.runvelocity.task.RunVelocity
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.HexFormat
import java.util.Properties

plugins {
    id("sculk.test-proxy-plugin")
    kotlin("plugin.serialization")
}

dependencies {
    compileOnly(libs.velocity.api)
    implementation(project(":sculk-velocity"))
    implementation(project(":sculk-commands-velocity"))
    implementation(project(":sculk-network"))
    implementation(project(":integration-tests:bot-driver"))
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

// The backend plugin's project sorts after this one, so its jar task must be configured first.
evaluationDependsOn(":integration-tests:velocity-backend")

val proxyDir = layout.buildDirectory.dir("proxy")
val backendDir = layout.buildDirectory.dir("proxy-backend")
val resultsFile = proxyDir.map { it.file("plugins/sculk-threading/results.properties") }
val matrix = serverMatrix()
val proxy = matrix.velocity
// The backend runs the newest Paper anchor, which the test client speaks without ViaVersion.
val backend = matrix.paperCurrent
val networkExample = project(":examples:network").tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }
val backendPlugin = project(":integration-tests:velocity-backend").tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }
val botJar = project(":integration-tests:bot").tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }
val botJava = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(matrix.client.java) }.map { it.executablePath.asFile.absolutePath }
val proxyPort = 25781
val backendPort = 25782

// Paper's own downloads service pins the build and its SHA-256; the proxy starts this jar itself.
val downloadBackend = tasks.register("downloadPaperBackend") {
    val jar = layout.buildDirectory.file("server-jars/paper-${backend.version}-${backend.build}.jar")
    inputs.property("build", "${backend.version}/${backend.build}")
    outputs.file(jar)
    doLast {
        val api = URI("https://fill.papermc.io/v3/projects/paper/versions/${backend.version}/builds/${backend.build}").toURL().openConnection()
        api.setRequestProperty("User-Agent", "sculk-studio-build")
        val download = ((JsonSlurper().parse(api.getInputStream()) as Map<*, *>)["downloads"] as Map<*, *>)["server:default"] as Map<*, *>
        val expected = (download["checksums"] as Map<*, *>)["sha256"] as String
        val file = jar.get().asFile.apply { parentFile.mkdirs() }
        URI(download["url"] as String).toURL().openStream().use { input -> file.outputStream().use(input::copyTo) }
        val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.readBytes()))
        if (actual != expected) {
            file.delete()
            throw GradleException("Paper ${backend.version} build ${backend.build} has SHA-256 $actual, expected $expected.")
        }
    }
}

val runProxy = tasks.register<RunVelocity>("threadingVelocity") {
    group = "sculk integration"
    description = "Runs the proxy scenarios, the network example and a Paper ${backend.version} backend on Velocity ${proxy.version} build ${proxy.build}."
    velocityVersion(proxy.version)
    build = DownloadsAPIService.Build.Specific(proxy.build)
    pluginJars(tasks.shadowJar.flatMap { it.archiveFile }, networkExample)
    runDirectory = proxyDir
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(proxy.java) }
    dependsOn(downloadBackend)
    inputs.file(backendPlugin)
    inputs.file(botJar)
    jvmArgs("-Xmx512m", "-Dsculk.development=true")
    jvmArgumentProviders.add {
        listOf(
            "-Dsculk.itest.paper.dir=${backendDir.get().asFile.absolutePath}",
            "-Dsculk.itest.paper.jar=${downloadBackend.get().outputs.files.singleFile.absolutePath}",
            "-Dsculk.itest.bot.jar=${botJar.get().asFile.absolutePath}",
            "-Dsculk.itest.bot.java=${botJava.get()}",
        )
    }
    standardInput = InputStream.nullInputStream()
    timeout = Duration.ofMinutes(12)
    doFirst {
        val proxyRoot = proxyDir.get().asFile.apply { mkdirs() }
        resultsFile.get().asFile.delete()
        // The example saves maintenance state; each run starts from its defaults.
        proxyDir.get().dir("plugins/sculk-network").asFile.deleteRecursively()
        // A fresh secret per run: modern forwarding and the network's frames are both signed with it.
        val secret = HexFormat.of().formatHex(ByteArray(24).also(SecureRandom()::nextBytes))
        proxyRoot.resolve("forwarding.secret").writeText(secret)
        proxyRoot.resolve("velocity.toml").writeText(velocityConfig())
        val backendRoot = backendDir.get().asFile.apply { mkdirs() }
        listOf("world/playerdata", "world/players", "plugins").forEach { backendRoot.resolve(it).deleteRecursively() }
        backendRoot.resolve("plugins").mkdirs()
        backendPlugin.get().asFile.copyTo(backendRoot.resolve("plugins/SculkNetworkBackend.jar"), overwrite = true)
        backendRoot.resolve("eula.txt").writeText("eula=true\n")
        backendRoot.resolve("server.properties").writeText(
            "online-mode=false\nserver-ip=127.0.0.1\nserver-port=$backendPort\nlevel-type=minecraft\\:flat\ngenerate-structures=false\n" +
                "spawn-protection=0\nwhite-list=false\nenforce-whitelist=false\n",
        )
        backendRoot.resolve("config").mkdirs()
        backendRoot.resolve("config/paper-global.yml").writeText(
            "proxies:\n  velocity:\n    enabled: true\n    online-mode: false\n    secret: '$secret'\n",
        )
    }
}

/** The proxy's whole configuration: offline, modern forwarding, and the one backend the suite starts. */
fun velocityConfig(): String =
    """
    config-version = "2.9"
    bind = "127.0.0.1:$proxyPort"
    motd = "<#09add3>A Velocity Server"
    show-max-players = 500
    online-mode = false
    force-key-authentication = false
    prevent-client-proxy-connections = false
    player-info-forwarding-mode = "modern"
    forwarding-secret-file = "forwarding.secret"
    announce-forge = false
    kick-existing-players = false
    sample-players-in-ping = false
    enable-player-address-logging = true

    [ping-passthrough]
    version = false
    players = false
    description = false
    favicon = false
    modinfo = false

    [packet-limiter]
    interval = 7
    packets-per-second = -1
    bytes-per-second = -1
    decompressed-bytes-per-second = 5242880

    [servers]
    lobby = "127.0.0.1:$backendPort"
    try = ["lobby"]

    [forced-hosts]

    [advanced]
    compression-threshold = 256
    compression-level = -1
    login-ratelimit = 3000
    connection-timeout = 5000
    read-timeout = 30000
    haproxy-protocol = false
    tcp-fast-open = false
    bungee-plugin-message-channel = true
    show-ping-requests = false
    failover-on-unexpected-server-disconnect = true
    announce-proxy-commands = true
    log-command-executions = false
    log-player-connections = true
    accepts-transfers = false
    enable-reuse-port = false
    command-rate-limit = 50
    forward-commands-if-rate-limited = true
    kick-after-rate-limited-commands = 0
    tab-complete-rate-limit = 10
    kick-after-rate-limited-tab-completes = 0

    [query]
    enabled = false
    port = $proxyPort
    map = "Velocity"
    show-plugins = false
    """.trimIndent() + "\n"

val networkScenarios = listOf(
    "network-backend-starts-behind-the-proxy",
    "network-without-a-player-has-no-carrier",
    "network-client-joins-the-backend",
    "network-request-crosses-plugin-messaging",
    "network-messages-and-requests-cross-both-ways",
    "network-client-frames-reach-no-handler",
)

tasks.register("verifyVelocity") {
    group = "sculk integration"
    description = "Runs the proxy scenarios, the network example and the Paper and Velocity network on real servers and checks every result."
    dependsOn(runProxy)
    doLast {
        val file = resultsFile.get().asFile
        if (!file.isFile) throw GradleException("Velocity wrote no results; the plugin did not run.")
        val properties = Properties().apply { file.reader().use(::load) }
        val lines = properties.stringPropertyNames().sorted().map { "  $it: ${properties.getProperty(it)}" }
        logger.lifecycle("Velocity ${proxy.version} with Paper ${backend.version} on Java ${proxy.java}:\n" + lines.joinToString("\n"))
        val failed = properties.stringPropertyNames().filterNot { properties.getProperty(it).startsWith("PASS") }
        val missing = (networkScenarios + "shutdown-reached").filterNot(properties.stringPropertyNames()::contains)
        if (failed.isNotEmpty() || missing.isNotEmpty()) {
            throw GradleException("Velocity scenarios failed: $failed; missing: $missing")
        }
    }
}
