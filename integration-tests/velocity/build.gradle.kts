import groovy.json.JsonSlurper
import studio.sculk.gradle.prepareTestServerDirectory
import studio.sculk.gradle.serverMatrix
import studio.sculk.gradle.serverRunLimit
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
    implementation(project(":sculk-resourcepack-velocity"))
    implementation(project(":sculk-doctor-velocity"))
    implementation(project(":sculk-connection-velocity"))
    // Shaded on purpose with LuckPerms absent from the proxy: the Doctor must report the missing integration.
    implementation(project(":sculk-luckperms"))
    implementation(project(":integration-tests:bot-driver"))
    implementation(project(":integration-tests:harness"))
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

// The backend plugin's and the runtime plugins' projects sort after this one, so their jar tasks must be configured first.
evaluationDependsOn(":integration-tests:velocity-backend")
evaluationDependsOn(":integration-tests:velocity-runtime")
evaluationDependsOn(":sculk-velocity-runtime")

val proxyDir = layout.buildDirectory.dir("proxy")
val backendDir = layout.buildDirectory.dir("proxy-backend")
val hubDir = layout.buildDirectory.dir("proxy-hub")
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
// A second proxy for the shared runtime: the main suite's plugin shades Sculk unrelocated and would clash with it.
val runtimeDir = layout.buildDirectory.dir("proxy-runtime")
val runtimeProxyPort = 25791
val runtimePlugin = project(":sculk-velocity-runtime").tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }
val runtimeTestPlugins = listOf("first", "second").map { name ->
    project(":integration-tests:velocity-runtime").tasks.named<Jar>("${name}Jar").flatMap { it.archiveFile }
}
val runtimeResults = listOf("first", "second").associateWith { name ->
    runtimeDir.map { it.file("plugins/sculk-runtime-$name/results.properties") }
}
val backendPort = 25782
val hubPort = 25783

// Paper's own downloads service pins the build and its SHA-256; the proxy starts this jar itself.
val downloadBackend = tasks.register("downloadPaperBackend") {
    // Locals, here and in the tasks below, so the actions capture values and not the build script (configuration cache).
    val backend = backend
    val jar =layout.buildDirectory.file("server-jars/paper-${backend.version}-${backend.build}.jar")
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
    description = "Runs the proxy scenarios, the network example and two Paper ${backend.version} backends on Velocity ${proxy.version} build ${proxy.build}."
    velocityVersion(proxy.version)
    build = DownloadsAPIService.Build.Specific(proxy.build)
    pluginJars(tasks.shadowJar.flatMap { it.archiveFile }, networkExample)
    runDirectory = proxyDir
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(proxy.java) }
    dependsOn(downloadBackend)
    inputs.file(backendPlugin)
    inputs.file(botJar)
    val proxyDir = proxyDir
    val backendDir = backendDir
    val hubDir = hubDir
    val resultsFile = resultsFile
    val backendPlugin = backendPlugin
    val backendJar = downloadBackend.map { it.outputs.files.singleFile }
    val botJar = botJar
    val botJava = botJava
    val backendPort = backendPort
    val hubPort = hubPort
    val config = velocityConfig(proxyPort)
    jvmArgs("-Xmx512m", "-Dsculk.development=true")
    jvmArgumentProviders.add {
        listOf(
            "-Dsculk.itest.paper.dir=${backendDir.get().asFile.absolutePath}",
            "-Dsculk.itest.hub.dir=${hubDir.get().asFile.absolutePath}",
            "-Dsculk.itest.paper.jar=${backendJar.get().absolutePath}",
            "-Dsculk.itest.bot.jar=${botJar.get().asFile.absolutePath}",
            "-Dsculk.itest.bot.java=${botJava.get()}",
        )
    }
    timeout = Duration.ofMinutes(12)
    // The proxy starts its two Paper backends itself; together they count as one run.
    usesService(serverRunLimit())
    doFirst {
        // Set as the task runs: the configuration cache stores only System.in, and run-task would hand the console to the proxy.
        (this as RunVelocity).standardInput = InputStream.nullInputStream()
        // A Paper directory behind this proxy on port, with a fresh world and no plugins left from earlier runs.
        fun prepareBackend(root: File, port: Int, secret: String) {
            prepareTestServerDirectory(root, port)
            root.resolve("plugins").deleteRecursively()
            root.resolve("plugins").mkdirs()
            root.resolve("config").mkdirs()
            root.resolve("config/paper-global.yml").writeText(
                "proxies:\n  velocity:\n    enabled: true\n    online-mode: false\n    secret: '$secret'\n",
            )
        }

        val proxyRoot = proxyDir.get().asFile.apply { mkdirs() }
        resultsFile.get().asFile.delete()
        // The example saves maintenance state; each run starts from its defaults.
        proxyDir.get().dir("plugins/sculk-network").asFile.deleteRecursively()
        // Fresh secrets per run, one for modern forwarding and one for the network: the network never reuses the forwarding secret.
        val secret = HexFormat.of().formatHex(ByteArray(24).also(SecureRandom()::nextBytes))
        proxyRoot.resolve("forwarding.secret").writeText(secret)
        proxyRoot.resolve("network.secret").writeText(HexFormat.of().formatHex(ByteArray(32).also(SecureRandom()::nextBytes)))
        proxyRoot.resolve("velocity.toml").writeText(config)
        // The lobby runs the backend plugin; the hub is a plain Paper the client switches to.
        prepareBackend(backendDir.get().asFile, backendPort, secret)
        backendPlugin.get().asFile.copyTo(backendDir.get().asFile.resolve("plugins/SculkNetworkBackend.jar"), overwrite = true)
        prepareBackend(hubDir.get().asFile, hubPort, secret)
    }
}

val runtimeProxy = tasks.register<RunVelocity>("runtimeVelocity") {
    group = "sculk integration"
    description = "Runs two plugins that share the sculk-velocity-runtime plugin on Velocity ${proxy.version} build ${proxy.build}."
    velocityVersion(proxy.version)
    build = DownloadsAPIService.Build.Specific(proxy.build)
    pluginJars(runtimePlugin)
    pluginJars(runtimeTestPlugins)
    runDirectory = runtimeDir
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(proxy.java) }
    val runtimeDir = runtimeDir
    val results = runtimeResults.values.toList()
    val config = velocityConfig(runtimeProxyPort)
    jvmArgs("-Xmx512m", "-Dsculk.development=true")
    timeout = Duration.ofMinutes(4)
    usesService(serverRunLimit())
    // The main proxy's suite runs first, so the two runs never share the machine.
    mustRunAfter(runProxy)
    doFirst {
        (this as RunVelocity).standardInput = InputStream.nullInputStream()
        val root = runtimeDir.get().asFile.apply { mkdirs() }
        results.forEach { it.get().asFile.delete() }
        listOf("sculk-runtime-first", "sculk-runtime-second").forEach { root.resolve("plugins/$it").deleteRecursively() }
        root.resolve("forwarding.secret").writeText(HexFormat.of().formatHex(ByteArray(24).also(SecureRandom()::nextBytes)))
        root.resolve("velocity.toml").writeText(config)
    }
}

/** The proxy's whole configuration on [port]: offline, modern forwarding, and the two backends the main suite starts. */
fun velocityConfig(port: Int): String =
    """
    config-version = "2.9"
    bind = "127.0.0.1:$port"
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
    hub = "127.0.0.1:$hubPort"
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
    port = $port
    map = "Velocity"
    show-plugins = false
    """.trimIndent() + "\n"

val runtimeScenarios = mapOf(
    "first" to listOf(
        "first-sculk-classes-come-from-the-sculk-plugin",
        "first-kotlin-and-kotlinx-come-from-the-sculk-plugin",
        "first-settings-load-through-the-shared-serialization",
        "first-coroutines-run-on-the-plugin-scope",
        "first-command-runs-through-the-shared-commands-module",
        "shutdown-reached",
    ),
    "second" to listOf(
        "second-sculk-classes-come-from-the-sculk-plugin",
        "second-a-kotlin-lambda-and-a-result-cross-between-plugins",
        "second-each-plugin-keeps-its-own-runtime-and-scope",
        "second-command-runs-beside-the-first-plugins-command",
        "shutdown-reached",
    ),
)

val networkScenarios = listOf(
    "network-backend-starts-behind-the-proxy",
    "network-without-a-player-has-no-carrier",
    "network-client-joins-the-backend",
    "network-request-crosses-plugin-messaging",
    "network-messages-and-requests-cross-both-ways",
    "network-client-frames-reach-no-handler",
    "packs-proxy-pack-loads-on-join",
    "packs-backend-pack-coexists-with-the-proxy-pack",
    "packs-a-backend-id-is-refused-for-a-proxy-pack",
    "packs-proxy-pack-keeps-its-place-across-a-server-switch",
    "packs-re-offering-a-loaded-proxy-pack-sends-nothing",
    "packs-removing-a-loaded-proxy-pack-pops-it",
    "packs-removing-an-unanswered-proxy-pack-pops-it-once-answered",
    "packs-a-stack-ends-when-the-player-leaves",
    "packs-a-declined-required-proxy-pack-kicks",
    "packs-a-declined-optional-proxy-pack-lets-the-player-stay",
    "packs-a-pending-proxy-pack-ends-disconnected-when-the-player-leaves",
    "doctor-startup-run-wrote-the-dump",
    "doctor-environment-checks-pass",
    "doctor-missing-integration-is-reported",
    "doctor-command-shows-the-report",
    "doctor-command-needs-the-permission",
    "connection-a-proxy-gate-refuses-with-its-message",
    "connection-a-status-ping-gets-the-proxy-motd",
    "connection-the-initial-chain-skips-a-stopped-server",
    "connection-configuration-steps-run-on-the-proxy",
    "connection-links-reach-the-client-through-the-proxy",
    "connection-a-signed-cookie-round-trips-through-the-proxy",
    "connection-a-transfer-sends-the-host-and-port",
    "commands-suspending-suggestions-carry-tooltips-through-the-proxy",
    "commands-a-refused-value-is-explained-while-it-is-typed",
    "commands-help-pages-answer-the-sender",
    "commands-a-player-body-refuses-another-sender",
    "commands-a-registration-handle-removes-its-command",
)

tasks.register("verifyVelocity") {
    group = "sculk integration"
    description = "Runs the proxy scenarios, the network example and the Paper and Velocity network on real servers and checks every result."
    dependsOn(runProxy, runtimeProxy)
    val resultsFile = resultsFile
    val proxy = proxy
    val backend = backend
    val scenarios = networkScenarios + "shutdown-reached"
    val runtimeFiles = runtimeResults.map { (name, file) -> Triple("the shared runtime's $name plugin", file, runtimeScenarios.getValue(name)) }
    doLast {
        val runs = listOf(Triple("Velocity ${proxy.version} with Paper ${backend.version}", resultsFile, scenarios)) + runtimeFiles
        val problems = runs.mapNotNull { (title, results, expected) ->
            val file = results.get().asFile
            if (!file.isFile) return@mapNotNull "$title wrote no results; the plugin did not run."
            val properties = Properties().apply { file.reader().use(::load) }
            val lines = properties.stringPropertyNames().sorted().map { "  $it: ${properties.getProperty(it)}" }
            logger.lifecycle("$title on Java ${proxy.java}:\n" + lines.joinToString("\n"))
            val failed = properties.stringPropertyNames().filterNot { properties.getProperty(it).startsWith("PASS") }
            val missing = expected.filterNot(properties.stringPropertyNames()::contains)
            if (failed.isEmpty() && missing.isEmpty()) null else "$title failed: $failed; missing: $missing"
        }
        if (problems.isNotEmpty()) throw GradleException("Velocity scenarios failed. " + problems.joinToString(" "))
    }
}
