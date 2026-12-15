package studio.sculk.tooling.doctor

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.BuildTool
import studio.sculk.tooling.IntegrationUpstreams
import studio.sculk.tooling.MinecraftVersions
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.PluginLayout
import studio.sculk.tooling.ProvidedApi
import studio.sculk.tooling.ProvidedApis
import studio.sculk.tooling.SculkModules

/**
 * The build-time Doctor catalogue: the checks behind the outages plugin authors hit most. SD007 and SD008, over
 * the compatibility report, live in `CompatibilityChecks`.
 * Ids are stable; a new check takes the next free id.
 */
@SculkInternal
public object BuildChecks {
    private const val CLASS_FILE_OFFSET = 44
    private const val KOTLIN_GROUP = "org.jetbrains.kotlin"
    private const val STDLIB = "kotlin-stdlib"
    private const val STDLIB_MARKER = "kotlin/Unit.class"

    /** Runs every check over [facts]. */
    public fun run(facts: BuildFacts, modules: SculkModules = SculkModules.bundled()): DoctorReport {
        val catalogue = catalogue(modules)
        return DoctorReport(catalogue.flatMap { it.run(facts) }, catalogue)
    }

    /** Every build-time check, in id order. */
    public fun catalogue(modules: SculkModules = SculkModules.bundled()): List<DoctorCheck<BuildFacts>> =
        listOf(javaLevel, kotlinTwice, MissingRuntimeEntry(modules), relocations, shadedProvidedApi, apiVersion, VelocityRuntime(modules))

    // Each finding names the setting that fixes it in the build tool the author uses.
    private fun BuildFacts.advice(gradle: String, maven: String): String = if (tool == BuildTool.MAVEN) maven else gradle

    private fun check(id: String, name: String, summary: String, body: (BuildFacts) -> List<Finding>) = object : DoctorCheck<BuildFacts> {
        override val id = id
        override val name = name
        override val summary = summary
        override fun run(facts: BuildFacts) = body(facts)
    }

    /** SD001: no class in the jar or a loaded library needs a newer Java than the plugin's servers run. */
    public val javaLevel: DoctorCheck<BuildFacts> = check(
        "SD001",
        "java-level",
        "Classes compiled for a newer Java than the server runs fail to load with UnsupportedClassVersionError.",
    ) { facts ->
        val limit = facts.minimumJava + CLASS_FILE_OFFSET
        val jars = listOf(facts.pluginJar) + facts.libraries.map { it.jar }
        jars.filter { it.maxClassMajor > limit }.map { jar ->
            Finding(
                "SD001",
                Severity.ERROR,
                "${jar.name} contains classes for Java ${jar.maxClassMajor - CLASS_FILE_OFFSET} (${jar.newestClasses.joinToString()}), " +
                    "but the servers this plugin declares run Java ${facts.minimumJava}.",
                facts.advice(
                    "Compile for Java ${facts.minimumJava} (options.release / jvmTarget), or raise api-version to a Minecraft version whose servers run newer Java.",
                    "Compile for Java ${facts.minimumJava} (maven.compiler.release), or raise api-version to a Minecraft version whose servers run newer Java.",
                ),
            )
        }
    }

    /** SD002: one plugin carries exactly one Kotlin standard library. */
    public val kotlinTwice: DoctorCheck<BuildFacts> = check(
        "SD002",
        "kotlin-stdlib-twice",
        "Two copies of the Kotlin standard library in one plugin class loader produce LinkageError and ClassCastException.",
    ) { facts ->
        val shadedCopies = facts.pluginJar.entries.filter { it == STDLIB_MARKER || it.endsWith("/$STDLIB_MARKER") }
        val loaded = facts.libraries.map { it.coordinates }.filter { it.group == KOTLIN_GROUP && it.name == STDLIB }
        buildList {
            if (shadedCopies.isNotEmpty() && loaded.isNotEmpty()) {
                add(
                    Finding(
                        "SD002",
                        Severity.ERROR,
                        "The jar contains the Kotlin standard library (${shadedCopies.first()}) and also asks the server to load ${loaded.first()}.",
                        facts.advice(
                            "Keep kotlin-stdlib out of the shaded set (the Sculk plugin excludes it under LIBRARY_LOADER) or use packaging SHADE.",
                            "Keep kotlin-stdlib out of maven-shade-plugin's artifactSet (mvn sculk:relocations prints it) or use packaging SHADE.",
                        ),
                    ),
                )
            }
            if (shadedCopies.size > 1) {
                add(
                    Finding(
                        "SD002",
                        Severity.ERROR,
                        "The jar contains the Kotlin standard library ${shadedCopies.size} times: ${shadedCopies.joinToString()}.",
                        "Relocate kotlin once, and do not shade a jar that already contains its own relocated Kotlin.",
                    ),
                )
            }
            if (loaded.map { it.version }.distinct().size > 1) {
                add(
                    Finding(
                        "SD002",
                        Severity.ERROR,
                        "The server is asked for several kotlin-stdlib versions: ${loaded.joinToString()}.",
                        "Declare one Kotlin version; the generated library list must come from one resolved graph.",
                    ),
                )
            }
            if (STDLIB_MARKER in facts.pluginJar.entries && facts.flavour != PluginFlavour.PAPER) {
                add(
                    Finding(
                        "SD002",
                        Severity.WARNING,
                        "The jar carries an unrelocated Kotlin standard library; " +
                            "${facts.flavour.metadataFile} plugins share class lookups, " +
                            "so another plugin's Kotlin can replace it.",
                        "Use packaging SHADE, which relocates kotlin and kotlinx under the plugin's package, or LIBRARY_LOADER on Paper.",
                    ),
                )
            }
        }
    }

    /** SD003: every Sculk module the plugin compiles against reaches the server exactly one way. */
    @SculkInternal
    public class MissingRuntimeEntry(private val modules: SculkModules) : DoctorCheck<BuildFacts> {
        override val id: String = "SD003"
        override val name: String = "missing-runtime-entry"
        override val summary: String =
            "A module the plugin compiles against but neither shades nor lists as a library fails with NoClassDefFoundError at run time."

        override fun run(facts: BuildFacts): List<Finding> = buildList {
            val loaded = facts.libraries.map { it.coordinates.group to it.coordinates.name }.toSet()
            val shaded = facts.shaded.map { it.group to it.name }.toSet()
            // Under VELOCITY_RUNTIME the proxy's sculk plugin provides its modules, and the plugin compiles against it too.
            val shared = if (PluginLayout.usesVelocityRuntime(facts.flavour, facts.packaging)) {
                modules.velocityRuntime() + SculkModules.VELOCITY_RUNTIME
            } else {
                emptySet()
            }
            val reaching = loaded + shaded
            val needed = facts.sculkModules.filterNot { modules.isBuildTimeOnly(it.name) }
            needed.filter { (it.group to it.name) !in reaching && it.name !in shared }.forEach { module ->
                add(
                    Finding(
                        id,
                        Severity.ERROR,
                        "The plugin compiles against ${module.name} but neither shades it nor asks the server to load it.",
                        facts.advice(
                            "Add it with sculk { modules(\"${module.name.removePrefix("sculk-")}\") } instead of a compileOnly dependency.",
                            "Give ${module.name} compile scope instead of provided, so the server loads it or maven-shade-plugin shades it.",
                        ),
                    ),
                )
            }
            facts.libraries.map { it.coordinates }.filter { (it.group to it.name) in shaded && it.name != STDLIB }.forEach { both ->
                add(
                    Finding(
                        id,
                        Severity.ERROR,
                        "$both is shaded into the jar and also loaded by the server, so two copies of its classes meet.",
                        facts.advice(
                            "Declare it in one configuration only: sculkLibrary to load it, implementation to shade it.",
                            "Remove it from maven-shade-plugin's artifactSet; the server loads it (mvn sculk:relocations prints the set to shade).",
                        ),
                    ),
                )
            }
            facts.libraries.map { it.coordinates }.filter { it.group == "studio.sculk" && modules.mustShade(it.name) }.forEach { module ->
                add(
                    Finding(
                        id,
                        Severity.ERROR,
                        "${module.name} links against another plugin's API, which Paper's library class loader cannot see.",
                        facts.advice(
                            "Shade it: modules added through sculk { modules(...) } are shaded automatically.",
                            "Add it to maven-shade-plugin's artifactSet; mvn sculk:relocations prints the configuration.",
                        ),
                    ),
                )
            }
            if (facts.flavour == PluginFlavour.VELOCITY && facts.libraries.isNotEmpty()) {
                add(
                    Finding(
                        id,
                        Severity.ERROR,
                        "Velocity has no library loader, but ${facts.libraries.size} libraries are listed for it.",
                        facts.advice(
                            "Move them from sculkLibrary to implementation so they are shaded.",
                            "Shade every library with maven-shade-plugin; mvn sculk:relocations prints the configuration.",
                        ),
                    ),
                )
            }
        }
    }

    /** SD004: relocations neither collide nor leave references behind. */
    public val relocations: DoctorCheck<BuildFacts> = check(
        "SD004",
        "relocation-collision",
        "Colliding relocations or unrelocated service entries make classes resolve to the wrong copy " +
            "or to nothing.",
    ) { facts ->
        val reserved =
            listOf(
                "java.",
                "javax.",
                "kotlin.",
                "kotlinx.",
                "studio.sculk.",
                "org.bukkit.",
                "io.papermc.",
                "com.velocitypowered.",
                "net.minecraft.",
            )
        buildList {
            facts.relocations.groupBy { it.from }.filterValues { it.size > 1 }.forEach { (from, clashing) ->
                add(
                    Finding(
                        "SD004",
                        Severity.ERROR,
                        "$from is relocated ${clashing.size} times: ${clashing.joinToString {
                            it.to
                        }}.",
                        "Keep one relocation per package.",
                    ),
                )
            }
            facts.relocations.groupBy { it.to }.filterValues { it.size > 1 }.forEach { (to, clashing) ->
                add(
                    Finding(
                        "SD004",
                        Severity.ERROR,
                        "${clashing.joinToString {
                            it.from
                        }} are all relocated to $to.",
                        "Give every relocated package its own target.",
                    ),
                )
            }
            facts.relocations.forEach { relocation ->
                facts.relocations.filter { it !== relocation && (relocation.to + ".").startsWith(it.from + ".") }.forEach { other ->
                    add(
                        Finding(
                            "SD004",
                            Severity.ERROR,
                            "${relocation.from} is relocated to ${relocation.to}, which the relocation of ${other.from} moves again.",
                            "Choose a relocation prefix outside every relocated package.",
                        ),
                    )
                }
                if (reserved.any { (relocation.to + ".").startsWith(it) }) {
                    add(
                        Finding(
                            "SD004",
                            Severity.ERROR,
                            "${relocation.from} is relocated into ${relocation.to}, a namespace that belongs to the JDK, Kotlin, Sculk or the server.",
                            "Relocate under your plugin's own package, such as com.example.myplugin.libs.",
                        ),
                    )
                }
            }
            val froms = facts.relocations.map { it.from }.toSet()
            if (("kotlin" in froms) != ("kotlinx" in froms) &&
                facts.pluginJar.entries.any { it.startsWith("kotlinx/") || it.contains("/kotlinx/") }
            ) {
                add(
                    Finding(
                        "SD004",
                        Severity.WARNING,
                        "Only one of kotlin and kotlinx is relocated, so the shaded kotlinx and the Kotlin it links against can come from different plugins.",
                        "Relocate kotlin and kotlinx together.",
                    ),
                )
            }
            facts.pluginJar.services.forEach { (service, providers) ->
                providers.filter { provider -> facts.relocations.any { provider.startsWith(it.from + ".") } }
                    .filter { provider -> provider.replace('.', '/') + ".class" !in facts.pluginJar.entries }
                    .forEach { provider ->
                        add(
                            Finding(
                                "SD004",
                                Severity.ERROR,
                                "META-INF/services/$service names $provider, but relocation moved that class, so ServiceLoader finds nothing.",
                                facts.advice(
                                    "Call mergeServiceFiles() on the shadow jar task; the Sculk plugin does under packaging SHADE.",
                                    "Add ServicesResourceTransformer to maven-shade-plugin's transformers.",
                                ),
                            ),
                        )
                    }
            }
        }
    }

    /** SD005: no shaded component is an API a server or another plugin provides, or a GPL library. */
    public val shadedProvidedApi: DoctorCheck<BuildFacts> = check(
        "SD005",
        "shaded-provided-api",
        "Shading a GPL plugin API makes the jar a GPL work, and shading any provided API breaks type identity (LICENSING.md).",
    ) { facts ->
        val byCoordinates = facts.shaded.mapNotNull { coordinates ->
            ProvidedApis.of(coordinates.group, coordinates.name)?.let {
                coordinates.toString() to
                    it
            }
        }
        val byPath = facts.pluginJar.entries.asSequence().filter { it.endsWith(".class") }
            .mapNotNull { path -> ProvidedApis.ofPath(path)?.let { path.substringBeforeLast('/') to it } }
            .distinctBy { it.second.owner }.toList()
        val classes = facts.pluginJar.entries.filter { it.endsWith(".class") }
        // A package a shaded integration module declares as provided, which ProvidedApis may not list.
        val byUpstream = facts.pluginJar.upstreams.flatMap { (module, packages) ->
            IntegrationUpstreams.paths(packages).mapNotNull { prefix ->
                classes.firstOrNull { it.startsWith(prefix) }?.let { found ->
                    found.substringBeforeLast('/') to
                        ProvidedApi("a package $module links against", prefix, null, listOf(prefix), ProvidedApi.Reason.PLUGIN)
                }
            }
        }.filter { (path, _) -> ProvidedApis.ofPath("$path/") == null }
        (byCoordinates + byPath + byUpstream).distinctBy { it.second.owner }.map { (what, api) ->
            Finding(
                "SD005",
                Severity.ERROR,
                "The jar shades ${api.owner} ($what): ${api.reason.explanation}.",
                facts.advice(
                    "Depend on it with compileOnly and declare the plugin as a dependency; never shade it.",
                    "Depend on it with provided scope and declare the plugin as a dependency; never shade it.",
                ),
            )
        }
    }

    /** SD006: the declared `api-version` exists, parses, and fits what the plugin compiles against. */
    public val apiVersion: DoctorCheck<BuildFacts> = check(
        "SD006",
        "api-version",
        "Without a valid api-version Paper loads the plugin as legacy; a wrong one keeps it off servers it supports.",
    ) { facts ->
        val declared = facts.apiVersion
        if (facts.flavour == PluginFlavour.VELOCITY) return@check emptyList()
        buildList {
            when {
                declared == null -> add(
                    Finding(
                        "SD006",
                        Severity.ERROR,
                        "${facts.flavour.metadataFile} declares no api-version.",
                        facts.advice(
                            "Set sculk { apiVersion = \"1.21.4\" }.",
                            "Set <apiVersion>1.21.4</apiVersion> in the sculk-maven-plugin configuration.",
                        ),
                    ),
                )

                !MinecraftVersions.isApiVersion(declared) -> add(
                    Finding(
                        "SD006",
                        Severity.ERROR,
                        "api-version '$declared' is not a Minecraft version.",
                        "Use a version such as 1.21.4 or 26.3.",
                    ),
                )

                else -> {
                    if (facts.sculkModules.isNotEmpty() && MinecraftVersions.compare(declared, MinecraftVersions.SCULK_FLOOR) < 0) {
                        add(
                            Finding(
                                "SD006",
                                Severity.WARNING,
                                "api-version $declared admits servers older than ${MinecraftVersions.SCULK_FLOOR}, which Sculk does not support.",
                                "Set apiVersion to ${MinecraftVersions.SCULK_FLOOR} or newer.",
                            ),
                        )
                    }
                    val compiled = facts.compiledPaperApi?.let(MinecraftVersions::minecraftOfPaperApi)
                    if (compiled != null && MinecraftVersions.compare(declared, compiled) > 0) {
                        add(
                            Finding(
                                "SD006",
                                Severity.WARNING,
                                "api-version $declared is newer than the Paper API $compiled the plugin compiles against.",
                                "Compile against the Paper API of the oldest server you declare, or lower api-version to $compiled.",
                            ),
                        )
                    }
                }
            }
        }
    }

    /** SD009: a plugin that depends on `sculk-velocity-runtime` leaves what it carries to it. */
    @SculkInternal
    public class VelocityRuntime(private val modules: SculkModules) : DoctorCheck<BuildFacts> {
        override val id: String = "SD009"
        override val name: String = "velocity-runtime"
        override val summary: String =
            "A plugin that shares the proxy's sculk plugin must not carry its own Kotlin or Sculk: " +
                "its classes would load first for that plugin and split every type the two share."

        override fun run(facts: BuildFacts): List<Finding> {
            PluginLayout.packagingProblem(facts.flavour, facts.packaging)?.let { problem ->
                return listOf(Finding(id, Severity.ERROR, problem, "Use packaging SHADE or LIBRARY_LOADER, or build a Velocity plugin."))
            }
            if (!PluginLayout.usesVelocityRuntime(facts.flavour, facts.packaging)) return emptyList()
            val carried = modules.velocityRuntime()
            val entries = facts.pluginJar.entries
            val duplicated = (
                carried.filter { "META-INF/sculk/$it.properties" in entries } +
                    facts.shaded.filter { it.group == PluginLayout.SCULK_GROUP && it.name in carried }.map { it.name }
                ).distinct().sorted()
            return buildList {
                if (STDLIB_MARKER in entries) {
                    add(
                        Finding(
                            id,
                            Severity.ERROR,
                            "The jar carries its own Kotlin standard library, unrelocated, beside the one sculk-velocity-runtime shares.",
                            facts.advice(
                                "Keep kotlin-stdlib out of implementation; the Sculk plugin leaves it out under VELOCITY_RUNTIME.",
                                "Give kotlin-stdlib provided scope and keep it out of maven-shade-plugin's artifactSet.",
                            ),
                        ),
                    )
                }
                if (duplicated.isNotEmpty()) {
                    add(
                        Finding(
                            id,
                            Severity.ERROR,
                            "The jar carries ${duplicated.joinToString()}, which sculk-velocity-runtime already shares.",
                            facts.advice(
                                "Add Sculk modules with sculk { modules(...) }, which leaves the runtime's own out of the jar.",
                                "Give them provided scope; the proxy's sculk plugin carries them.",
                            ),
                        ),
                    )
                }
                if (PluginLayout.VELOCITY_RUNTIME_REQUIREMENT !in entries) {
                    add(
                        Finding(
                            id,
                            Severity.WARNING,
                            "The jar does not say which Sculk it was built against, so the proxy's sculk plugin cannot report " +
                                "when it is too old to serve it.",
                            "Write ${PluginLayout.VELOCITY_RUNTIME_REQUIREMENT} with sculk=<version>; the Sculk Gradle plugin does.",
                        ),
                    )
                }
            }
        }
    }
}
