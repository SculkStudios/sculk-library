package studio.sculk.gradle

import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import xyz.jpenilla.runpaper.task.RunServer
import xyz.jpenilla.runtask.service.DownloadsAPIService
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.Properties

/**
 * Every real server Sculk's suites run on, read from `gradle/servers.json`: the one place a server
 * version or build changes. `updateServerMatrix` moves the pins to the newest builds (stable, or of a pre-release line) and
 * `checkServerMatrix` keeps the version catalog and COMPATIBILITY.md in step with them.
 */
class ServerMatrix(
    /** Every Paper anchor, oldest first; only the newest may be a pre-release. */
    val paper: List<Server>,
    val folia: Server,
    val canvas: Server,
    val velocity: Server,
    /** The test client (ADR-0029): the protocol it speaks, and the ViaVersion that lets it join older servers. */
    val client: Client,
    /** Third-party plugins the integration suite installs (ADR-0040), each pinned by URL and SHA-256. */
    val plugins: List<Plugin> = emptyList(),
) {
    class Plugin(val name: String, val version: String, val url: String, val sha256: String) {
        internal fun toJson(): String = "{ \"name\": \"$name\", \"version\": \"$version\", \"url\": \"$url\", \"sha256\": \"$sha256\" }"
    }

    /**
     * The pinned plugin [name]. ViaVersion is the client's pin, so the suites and the client never run
     * two ViaVersion builds.
     */
    fun plugin(name: String): Plugin {
        plugins.firstOrNull { it.name == name }?.let { return it }
        if (name == "ViaVersion") return Plugin(name, client.viaVersion, client.viaVersionUrl, client.viaVersionSha256)
        throw GradleException("$FILE pins no plugin named $name.")
    }

    class Client(
        val version: String,
        val java: Int,
        val viaVersion: String,
        val viaVersionSha256: String,
        /** The pre-release Paper anchor the preview client (`:integration-tests:bot:previewShadowJar`) joins, if any. */
        val preview: Preview? = null,
    ) {
        val viaVersionUrl: String get() = "https://github.com/ViaVersion/ViaVersion/releases/download/$viaVersion/ViaVersion-$viaVersion.jar"

        /** Whether [server] is joined by the preview client, which speaks its protocol without ViaVersion. */
        fun previewFor(server: Server): Boolean = preview != null && server.platform == Platform.PAPER && server.version == preview.version

        internal fun toJson(): String {
            val previewJson = preview?.let { ", \"preview\": { \"version\": \"${it.version}\", \"protocol\": ${it.protocol} }" }.orEmpty()
            return "{ \"version\": \"$version\", \"java\": $java, \"viaversion\": \"$viaVersion\", \"viaversionSha256\": \"$viaVersionSha256\"$previewJson }"
        }
    }

    /** A pre-release [version] and the protocol number in its `version.json`, which the server checks at login. */
    class Preview(val version: String, val protocol: Int)

    enum class Platform(val label: String) { PAPER("Paper"), FOLIA("Folia"), CANVAS("Canvas"), VELOCITY("Velocity") }

    class Server(
        val platform: Platform,
        val version: String,
        val build: Int,
        val java: Int,
        /** A 1.21.x Paper API snapshot; 26.x APIs are published per build as `<version>.build.<n>-stable`. */
        private val api: String? = null,
        /** Canvas is not on Fill, so its jar is pinned by hash here; null only for an unpinned canary build. */
        val sha256: String? = null,
        /** Fill's channel for [build]: `stable`, or `alpha` and `beta` for release candidates, snapshots and unproven releases. */
        val channel: String = STABLE,
    ) {
        val id: String get() = platform.label + version.filter(Char::isLetterOrDigit)
        val isRegionized: Boolean get() = platform == Platform.FOLIA || platform == Platform.CANVAS

        /** Not on Fill's stable channel: tested and documented as such, never the API Sculk compiles against. */
        val isPreRelease: Boolean get() = channel != STABLE

        /** How documents name this pre-release: `RC` for `26.4-rc-2`, `alpha channel` for a release Fill still ships as alpha. */
        val stageLabel: String get() = if (version != release) "RC" else "$channel channel"

        /** The release this build leads to: `26.4` for `26.4-rc-2`, `4.3.2` for `4.3.2-SNAPSHOT`. */
        val release: String get() = version.substringBefore('-')

        /** Paper 26.4 and its forks read `bukkit.yml` and `spigot.yml` settings from Paper's own configuration files. */
        val mergesBukkitConfig: Boolean
            get() {
                if (platform == Platform.VELOCITY) return false
                val (major, minor) = release.split('.').map(String::toInt)
                return major > 26 || major == 26 && minor >= 4
            }

        /** The API artifact version built from the same commit as this server; Velocity's API is versioned like the proxy. */
        val apiVersion: String get() = api ?: if (platform == Platform.VELOCITY) version else "$version.build.$build-$channel"

        val jarUrl: String?
            get() = if (platform == Platform.CANVAS) "https://jenkins.canvasmc.io/job/Canvas/$build/artifact/canvas-server/build/libs/canvas-build.$build.jar" else null

        val label: String get() = "${platform.name} $version on Java $java"

        fun withBuild(build: Int, sha256: String? = this.sha256, channel: String = this.channel): Server =
            Server(platform, version, build, java, api, sha256, channel)

        fun withVersion(version: String, build: Int, channel: String = STABLE): Server = Server(platform, version, build, java, null, null, channel)

        internal fun toJson(): String = buildString {
            append("{ \"version\": \"$version\", \"build\": $build, \"java\": $java")
            if (isPreRelease) append(", \"channel\": \"$channel\"")
            api?.let { append(", \"api\": \"$it\"") }
            sha256?.let { append(", \"sha256\": \"$it\"") }
            append(" }")
        }
    }

    val paperFloor: Server get() = paper.first()

    /** The newest stable Paper anchor: the API Sculk's adapters compile against. */
    val paperCurrent: Server get() = paper.last { !it.isPreRelease }

    /** The next Minecraft version before Fill marks a build stable, tested beside the current anchor until then. */
    val paperPreview: Server? get() = paper.last().takeIf(Server::isPreRelease)

    /** The floor, the current anchor and the preview, if any: the Paper servers of suites that skip the middle anchors. */
    val paperBounds: List<Server> get() = listOfNotNull(paperFloor, paperCurrent, paperPreview)

    /** One server per threading model: the Paper bounds, Folia and Canvas. */
    val all: List<Server> get() = paperBounds + folia + canvas
    val paperAndFolia: List<Server> get() = paperBounds + folia

    fun toJson(): String = buildString {
        appendLine("{")
        appendLine("  \"paper\": [")
        appendLine(paper.joinToString(",\n") { "    ${it.toJson()}" })
        appendLine("  ],")
        appendLine("  \"folia\": ${folia.toJson()},")
        appendLine("  \"canvas\": ${canvas.toJson()},")
        appendLine("  \"velocity\": ${velocity.toJson()},")
        append("  \"client\": ${client.toJson()}")
        if (plugins.isEmpty()) {
            appendLine()
        } else {
            appendLine(",")
            appendLine("  \"plugins\": [")
            appendLine(plugins.joinToString(",\n") { "    ${it.toJson()}" })
            appendLine("  ]")
        }
        appendLine("}")
    }

    companion object {
        const val FILE: String = "gradle/servers.json"

        /** Fill's channel for release builds; any other channel marks a pre-release pin. */
        const val STABLE: String = "stable"

        /** `-Psculk.servers=latest` runs the newest builds of the pinned versions instead: the canary. */
        const val MODE_PROPERTY: String = "sculk.servers"

        private const val CACHE_KEY = "studio.sculk.serverMatrix"

        /** The matrix for this build, read once per build and kept on the root project. */
        fun of(project: Project): ServerMatrix {
            val extra = project.rootProject.extensions.extraProperties
            if (extra.has(CACHE_KEY)) return extra.get(CACHE_KEY) as ServerMatrix
            val pinned = pinned(project)
            val matrix = when (val mode = project.providers.gradleProperty(MODE_PROPERTY).orNull) {
                null, "pinned" -> pinned
                "latest" -> {
                    // Fill is asked outside Gradle's view, so the configuration cache must never replay an earlier answer.
                    project.providers.of(ChangesEveryBuild::class.java) {}.get()
                    UpstreamBuilds().latest(pinned).matrix.also { project.logger.lifecycle("Running the newest server builds:\n${it.toJson()}") }
                }
                else -> throw GradleException("-P$MODE_PROPERTY=$mode: expected 'pinned' or 'latest'.")
            }
            extra.set(CACHE_KEY, matrix)
            return matrix
        }

        /** The pinned matrix, never the canary's. Read through Gradle, so the configuration cache sees an edit to the pins. */
        fun pinned(project: Project): ServerMatrix = parse(
            project.providers.fileContents(project.rootProject.layout.projectDirectory.file(FILE)).asText.orNull
                ?: throw GradleException("$FILE is missing; it pins every server the suites run on."),
            FILE,
        )

        fun read(file: File): ServerMatrix {
            if (!file.isFile) throw GradleException("$file is missing; it pins every server the suites run on.")
            return parse(file.readText(), file.toString())
        }

        /** Parses servers.json's [text]; [file] names it in errors. */
        fun parse(text: String, file: String): ServerMatrix {
            val root = JsonSlurper().parseText(text) as Map<*, *>

            fun server(platform: Platform, node: Any?): Server {
                val map = node as? Map<*, *> ?: throw GradleException("$file: '${platform.label.lowercase()}' must be an object.")
                fun int(key: String) = (map[key] as? Number)?.toInt() ?: throw GradleException("$file: ${platform.label} '$key' is missing.")
                val version = map["version"] as? String ?: throw GradleException("$file: ${platform.label} 'version' is missing.")
                val channel = map["channel"] as? String ?: STABLE
                return Server(platform, version, int("build"), int("java"), map["api"] as? String, map["sha256"] as? String, channel)
            }

            val paper = (root["paper"] as? List<*>)?.map { server(Platform.PAPER, it) }.orEmpty()
            if (paper.isEmpty()) throw GradleException("$file: 'paper' must list at least one anchor, oldest first.")
            if (paper.first().isPreRelease || paper.dropLast(1).any(Server::isPreRelease)) {
                throw GradleException("$file: only the newest Paper anchor may be a pre-release, and it needs a stable anchor before it.")
            }
            val canvas = server(Platform.CANVAS, root["canvas"])
            if (canvas.sha256 == null) throw GradleException("$file: Canvas needs a 'sha256'; its jar does not come from Fill.")
            val client = root["client"] as? Map<*, *> ?: throw GradleException("$file: 'client' must be an object.")
            fun clientField(key: String) = client[key]?.toString() ?: throw GradleException("$file: client '$key' is missing.")
            val preview = (client["preview"] as? Map<*, *>)?.let { node ->
                val version = node["version"] as? String ?: throw GradleException("$file: client preview 'version' is missing.")
                val protocol = (node["protocol"] as? Number)?.toInt() ?: throw GradleException("$file: client preview 'protocol' is missing.")
                Preview(version, protocol)
            }
            // Each release candidate, and the release, has its own protocol number, so the preview client moves with the pin.
            if (preview != null && preview.version != paper.last().takeIf(Server::isPreRelease)?.version) {
                throw GradleException("$file: the client preview is for ${preview.version}, which is not the pre-release Paper anchor.")
            }
            val plugins = (root["plugins"] as? List<*>).orEmpty().map { node ->
                val map = node as? Map<*, *> ?: throw GradleException("$file: each of 'plugins' must be an object.")
                fun field(key: String) = map[key]?.toString() ?: throw GradleException("$file: a plugin's '$key' is missing.")
                Plugin(field("name"), field("version"), field("url"), field("sha256"))
            }
            return ServerMatrix(
                paper,
                server(Platform.FOLIA, root["folia"]),
                canvas,
                server(Platform.VELOCITY, root["velocity"]),
                Client(clientField("version"), (client["java"] as Number).toInt(), clientField("viaversion"), clientField("viaversionSha256"), preview),
                plugins,
            )
        }
    }
}

/** A configuration input that differs on every build, so a configuration cache entry that reads it is never reused. */
abstract class ChangesEveryBuild : ValueSource<Long, ValueSourceParameters.None> {
    override fun obtain(): Long = System.nanoTime()
}

/** The matrix for this build; see [ServerMatrix.of]. */
fun Project.serverMatrix(): ServerMatrix = ServerMatrix.of(this)

/**
 * Held by every task that runs a real server, so a build never runs more of them at once than
 * `-Psculk.itest.parallel` allows (1 by default), whichever suites, `--parallel` or the configuration
 * cache ask for: each server takes gigabytes, its test clients more.
 */
abstract class ServerRunLimit : BuildService<BuildServiceParameters.None> {
    companion object {
        const val PARALLEL_PROPERTY: String = "sculk.itest.parallel"
    }
}

/** The one [ServerRunLimit] of this build; every task that starts a server declares `usesService` with it. */
fun Project.serverRunLimit(): Provider<ServerRunLimit> =
    gradle.sharedServices.registerIfAbsent("sculkServerRuns", ServerRunLimit::class.java) {
        maxParallelUsages.set(providers.gradleProperty(ServerRunLimit.PARALLEL_PROPERTY).map(String::toInt).orElse(1))
    }

/**
 * `server.properties` for a test server on [port]: offline but bound to loopback, so nothing on the
 * network can join it, on a flat world without structures. [peaceful] keeps hostile mobs away from idle
 * test clients; a suite that spawns monsters itself turns it off. Keys an anchor no longer has are ignored.
 */
fun testServerProperties(port: Int, peaceful: Boolean = true, extra: Map<String, String> = emptyMap()): String =
    "online-mode=false\nserver-ip=127.0.0.1\nserver-port=$port\nlevel-type=minecraft\\:flat\ngenerate-structures=false\n" +
        "spawn-protection=0\ndifficulty=${if (peaceful) "peaceful" else "easy"}\nspawn-monsters=false\nspawn-animals=false\n" +
        "spawn-npcs=false\n" +
        // 26.3 turns the whitelist on by default, which would keep the test client out.
        "white-list=false\nenforce-whitelist=false\n" +
        extra.entries.joinToString("") { (key, value) -> "$key=$value\n" }

/**
 * A `bukkit.yml` with no natural spawning: 26.x moved the spawn switches out of `server.properties`, and
 * Bukkit's caps hold on every anchor up to 26.3. The server fills in every other key and keeps these.
 */
const val NO_NATURAL_SPAWNING: String =
    "spawn-limits:\n  monsters: 0\n  animals: 0\n  water-animals: 0\n  water-ambient: 0\n  water-underground-creature: 0\n" +
        "  axolotls: 0\n  ambient: 0\n" +
        // Test clients join from one address, often back to back; Bukkit's join throttle would turn them away.
        "settings:\n  connection-throttle: -1\n"

/** [NO_NATURAL_SPAWNING] for Paper 26.4 and later, which read spawn limits per world from `paper-world-defaults.yml`. */
const val NO_NATURAL_SPAWNING_PER_WORLD: String =
    "entities:\n  spawning:\n    spawn-limits:\n      ambient: 0\n      axolotls: 0\n      creature: 0\n      monster: 0\n" +
        "      underground_water_creature: 0\n      water_ambient: 0\n      water_creature: 0\n"

/**
 * Prepares a reused server directory for a deterministic run: the worlds are deleted, so every run
 * starts from a fresh flat world with no player, entity or block a previous run left, and the server
 * files are rewritten. The server's caches and libraries are kept, as they are slow to rebuild.
 *
 * Paper 26.4 merged `bukkit.yml` into its own files ([mergedConfig]): spawn limits move to
 * `paper-world-defaults.yml` and the join throttle to `paper-global.yml`, which also takes Folia's
 * and Canvas's region size, [gridExponent].
 */
fun prepareTestServerDirectory(
    dir: File,
    port: Int,
    peaceful: Boolean = true,
    mobSpawning: Boolean = false,
    serverProperties: Map<String, String> = emptyMap(),
    mergedConfig: Boolean = false,
    gridExponent: Int? = null,
) {
    dir.mkdirs()
    listOf("world", "world_nether", "world_the_end").forEach { dir.resolve(it).deleteRecursively() }
    dir.resolve("eula.txt").writeText("eula=true\n")
    dir.resolve("server.properties").writeText(testServerProperties(port, peaceful, serverProperties))
    val bukkit = dir.resolve("bukkit.yml")
    val config = dir.resolve("config")
    // Minimal files: the server fills in every other key and keeps these.
    val global = buildString {
        if (mergedConfig) append("misc:\n  connection-throttle: -1\n")
        gridExponent?.let { append("threaded-regions:\n  grid-exponent: $it\n") }
    }
    if (global.isNotEmpty()) config.mkdirs().also { config.resolve("paper-global.yml").writeText(global) }
    if (mergedConfig) {
        bukkit.delete()
        val worldDefaults = config.resolve("paper-world-defaults.yml")
        if (mobSpawning) worldDefaults.delete() else config.mkdirs().also { worldDefaults.writeText(NO_NATURAL_SPAWNING_PER_WORLD) }
    } else if (mobSpawning) {
        bukkit.delete()
    } else {
        bukkit.writeText(NO_NATURAL_SPAWNING)
    }
}

/**
 * Registers a task that runs [server] with [pluginJar] in [runDirectory] and stops when the plugin
 * shuts the server down. [gridExponent] configures Folia's and Canvas's region size;
 * [systemProperties] reach the plugin through `System.getProperty`.
 */
fun Project.registerServerRun(
    taskName: String,
    server: ServerMatrix.Server,
    pluginJar: Provider<RegularFile>,
    port: Int,
    gridExponent: Int? = null,
    systemProperties: Map<String, String> = emptyMap(),
    /** Other plugins to load beside [pluginJar], such as an example the plugin checks. */
    otherPlugins: List<Provider<RegularFile>> = emptyList(),
    /** Lets the plugin start the test client (ADR-0029); servers older than the client also get ViaVersion. */
    client: Boolean = false,
    /** Third-party plugins from `gradle/servers.json` to install, by name, each checked against its SHA-256. */
    pinnedPlugins: List<String> = emptyList(),
    /** Off for a suite that needs the hostile mobs it spawns itself: peaceful removes them. */
    peaceful: Boolean = true,
    /** On for a suite that needs the server to spawn mobs naturally. */
    mobSpawning: Boolean = false,
    /** More `server.properties` entries, such as `max-players` for a load test; written after the defaults, so they win. */
    serverProperties: Map<String, String> = emptyMap(),
): TaskProvider<RunServer> {
    val runDirectory = layout.buildDirectory.dir("servers/${taskName.removePrefix("run")}")
    val download = server.jarUrl?.let { url -> registerVerifiedDownload("${server.id}b${server.build}", url, server.sha256) }
    // Registered before the run task: Gradle forbids registering tasks while another is configured.
    val matrix = serverMatrix()
    val via = if (client && server.version != matrix.client.version && !matrix.client.previewFor(server)) {
        registerVerifiedDownload("ViaVersion${matrix.client.viaVersion.filter(Char::isDigit)}", matrix.client.viaVersionUrl, matrix.client.viaVersionSha256)
    } else {
        null
    }
    val pinned = pinnedPlugins.map(matrix::plugin).map { plugin ->
        val id = "${plugin.name}${plugin.version.filter(Char::isLetterOrDigit)}"
        registerVerifiedDownload(id, plugin.url, plugin.sha256) to layout.buildDirectory.file("server-jars/$id.jar")
    }
    val toolchains = extensions.getByType<JavaToolchainService>()
    val limit = serverRunLimit()
    return tasks.register<RunServer>(taskName) {
        group = "sculk integration"
        description = "Runs ${server.platform.label} ${server.version} build ${server.build} on Java ${server.java}" +
            gridExponent?.let { " at grid-exponent $it" }.orEmpty() + "."
        minecraftVersion(server.version)
        if (download != null) {
            dependsOn(download)
            serverJar(layout.buildDirectory.file("server-jars/${server.id}b${server.build}.jar"))
        } else {
            // Fill builds are pinned by number; run-task checks each download against Fill's SHA-256.
            if (server.platform == ServerMatrix.Platform.FOLIA) downloadsApiService.set(DownloadsAPIService.folia(project))
            build.set(DownloadsAPIService.Build.Specific(server.build))
        }
        pluginJars(pluginJar)
        otherPlugins.forEach { pluginJars(it) }
        pinned.forEach { (download, jar) ->
            dependsOn(download)
            pluginJars(jar)
        }
        if (client) withTestClient(translated = via != null, preview = matrix.client.previewFor(server), clientJava = matrix.client.java)
        via?.let { download ->
            dependsOn(download)
            pluginJars(layout.buildDirectory.file("server-jars/ViaVersion${matrix.client.viaVersion.filter(Char::isDigit)}.jar"))
        }
        this.runDirectory.set(runDirectory)
        javaLauncher.set(toolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(server.java)) })
        jvmArgs("-Xmx2g", "-Dcom.mojang.eula.agree=true", "-Dsculk.development=true", "-Dsculk.itest.platform=${server.platform}")
        systemProperties.forEach { (key, value) -> jvmArgs("-D$key=$value") }
        gridExponent?.let { jvmArgs("-Dsculk.itest.gridExponent=$it") }
        // Set as the task runs: the configuration cache stores only System.in, and run-task would hand the console to the server.
        doFirst { (this as RunServer).standardInput = InputStream.nullInputStream() }
        timeout.set(Duration.ofMinutes(10))
        usesService(limit)
        doFirst {
            val dir = runDirectory.get().asFile
            // The run directory is reused: a server that dies before its plugin writes must not be
            // verified against the previous run's files, nor its bot logs mixed with this run's.
            dir.resolve("plugins").listFiles().orEmpty().filter(File::isDirectory).forEach { plugin ->
                plugin.resolve("results.properties").delete()
                plugin.resolve("registry-keys.txt").delete()
                plugin.resolve("exercised.properties").delete()
            }
            dir.listFiles { file -> file.name.startsWith("bot-") && file.name.endsWith(".log") }.orEmpty().forEach { it.delete() }
            prepareTestServerDirectory(dir, port, peaceful, mobSpawning, serverProperties, server.mergesBukkitConfig, gridExponent)
        }
    }
}

/** Passes the test client's jar (the preview client's on a pre-release anchor), the Java that runs it, and whether ViaVersion bridges it. */
private fun RunServer.withTestClient(translated: Boolean, preview: Boolean, clientJava: Int) {
    val jarTask = if (preview) "previewShadowJar" else "shadowJar"
    val botJar = project.project(":integration-tests:bot").tasks.named<org.gradle.jvm.tasks.Jar>(jarTask).flatMap { it.archiveFile }
    val java = project.extensions.getByType<JavaToolchainService>()
        .launcherFor { languageVersion.set(JavaLanguageVersion.of(clientJava)) }
        .map { it.executablePath.asFile.absolutePath }
    inputs.file(botJar)
    jvmArgumentProviders.add {
        listOf(
            "-Dsculk.itest.bot.jar=${botJar.get().asFile.absolutePath}",
            "-Dsculk.itest.bot.java=${java.get()}",
            "-Dsculk.itest.bot.translated=$translated",
        )
    }
}

/**
 * Downloads [url] once into `server-jars/[id].jar` and refuses it unless it hashes to [sha256]; a
 * server or plugin jar is code that runs. [verifiedJar] names the file, for [registerServerRun]'s `otherPlugins`.
 */
fun Project.registerVerifiedDownload(id: String, url: String, sha256: String?) =
    tasks.findByName("download$id")?.let { tasks.named("download$id") } ?: tasks.register("download$id") {
        val jar = layout.buildDirectory.file("server-jars/$id.jar")
        // Pinned jars are shared by hash across projects and builds, so CI can cache one folder and a fresh runner skips the download.
        val shared = sha256?.let { gradle.gradleUserHomeDir.resolve("sculk-server-jars/$it.jar") }
        inputs.property("url", url)
        inputs.property("sha256", sha256.orEmpty())
        outputs.file(jar)
        doLast {
            val file = jar.get().asFile.apply { parentFile.mkdirs() }
            fun hash(of: File) = MessageDigest.getInstance("SHA-256").digest(of.readBytes()).joinToString("") { "%02x".format(it) }
            if (shared != null && shared.isFile && hash(shared) == sha256) {
                shared.copyTo(file, overwrite = true)
                return@doLast
            }
            URI(url).toURL().openStream().use { input -> file.outputStream().use(input::copyTo) }
            val actual = hash(file)
            when {
                // Only the canary runs an unpinned jar: the newest build, to learn whether it breaks Sculk.
                sha256 == null -> logger.warn("$id server jar is not pinned; it hashed to $actual.")
                actual != sha256 -> {
                    file.delete()
                    throw GradleException("$id server jar has SHA-256 $actual, expected $sha256.")
                }
            }
            // Parallel projects pin the same jars: publish through a private temp file and an atomic rename.
            shared?.let {
                val temp = file.copyTo(it.resolveSibling("${it.name}.${System.nanoTime()}.tmp").apply { parentFile.mkdirs() })
                Files.move(temp.toPath(), it.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

/** The jar [registerVerifiedDownload] writes for [id]; a task that reads it must depend on `download[id]`. */
fun Project.verifiedJar(id: String): Provider<RegularFile> = layout.buildDirectory.file("server-jars/$id.jar")

/**
 * Registers [taskName], which runs after [runs] and fails unless every line each plugin wrote to its
 * results file starts with PASS or SKIP, and every key in [required] is present.
 */
fun Project.registerResultsVerification(
    taskName: String,
    description: String,
    runs: List<Pair<String, TaskProvider<RunServer>>>,
    resultsPath: String,
    required: List<String> = emptyList(),
) = tasks.register(taskName) {
    group = "sculk integration"
    this.description = description
    dependsOn(runs.map { it.second })
    val files = runs.map { (label, run) -> label to run.flatMap { it.runDirectory }.map { it.file(resultsPath).asFile } }
    doLast {
        val report = StringBuilder()
        var failed = false
        files.forEach { (label, file) ->
            report.appendLine("$label:")
            val path: File = file.get()
            if (!path.isFile) {
                failed = true
                report.appendLine("  FAIL: no results were written")
                return@forEach
            }
            val results = Properties().apply { path.reader().use(::load) }
            results.stringPropertyNames().sorted().forEach { key ->
                val value = results.getProperty(key)
                if (!value.startsWith("PASS") && !value.startsWith("SKIP")) failed = true
                report.appendLine("  $key: $value")
            }
            required.filterNot(results::containsKey).forEach { missing ->
                failed = true
                report.appendLine("  FAIL: $missing did not report")
            }
        }
        logger.lifecycle(report.toString())
        if (failed) throw GradleException("Integration scenarios failed; see the report above.")
    }
}
