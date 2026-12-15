package studio.sculk.doctor

import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.FindingAudience
import studio.sculk.diagnostics.Severity
import studio.sculk.getOrNull
import studio.sculk.runtime.PlatformInfo
import studio.sculk.version.MinecraftVersion

/**
 * The runtime Doctor catalogue: what a live server can show that a build cannot. Ids continue the build
 * catalogue in the `SD1xx` range; they are stable and never reused.
 */
@SculkExperimental
public object RuntimeChecks {
    private const val SCULK_JAVA_FLOOR = 21
    private const val JAVA_FOR_26 = 25
    private const val FIRST_YEAR_VERSION = 26
    private const val WARNING_LINES = 5
    private const val CORE_MODULE = "sculk-core"

    /** Every runtime check, in id order, judged against [anchors]. */
    public fun catalogue(anchors: TestedAnchors = TestedAnchors.bundled()): List<DoctorCheck<RuntimeFacts>> = listOf(
        javaRuntime,
        serverVersion(anchors),
        foliaSupported,
        sharedRuntimes,
        moduleVersions,
        packetBackend(anchors),
        integrations(anchors),
        unloadedPlugins,
        loggedWarnings,
        commandTree,
    )

    private fun check(id: String, name: String, summary: String, body: (RuntimeFacts) -> List<Finding>) =
        object : DoctorCheck<RuntimeFacts> {
            override val id = id
            override val name = name
            override val summary = summary
            override fun run(facts: RuntimeFacts) = body(facts)
        }

    /** SD101: the Java running the server can load the plugin and runs the Minecraft version it hosts. */
    public val javaRuntime: DoctorCheck<RuntimeFacts> = check(
        "SD101",
        "java-runtime",
        "A server on an older Java than the plugin or its Minecraft version needs fails with UnsupportedClassVersionError.",
    ) { facts ->
        val server = facts.server
        val forMinecraft = when {
            server.kind.isProxy -> JAVA_FOR_26
            server.minecraft != null && server.minecraft.major >= FIRST_YEAR_VERSION -> JAVA_FOR_26
            else -> SCULK_JAVA_FLOOR
        }
        val needed = maxOf(facts.plugin.classFileJava, forMinecraft, SCULK_JAVA_FLOOR)
        if (server.javaVersion >= needed) return@check emptyList()
        val why = when (needed) {
            facts.plugin.classFileJava -> "${facts.plugin.name} is compiled for Java ${facts.plugin.classFileJava}"
            forMinecraft -> "${server.brand} needs Java $forMinecraft"
            else -> "Sculk needs Java $SCULK_JAVA_FLOOR"
        }
        listOf(
            Finding(
                "SD101",
                Severity.ERROR,
                "The server runs Java ${server.javaVersion}, but $why.",
                "Start the server with Java $needed or newer.",
                kind = "java-too-old",
            ),
        )
    }

    /** SD102: the server is a version Sculk supports, ideally one it was tested on, and one the plugin declares. */
    public fun serverVersion(anchors: TestedAnchors): DoctorCheck<RuntimeFacts> = check(
        "SD102",
        "server-version",
        "A server outside Sculk's supported range, or one newer than any it was tested on, may lack API Sculk calls.",
    ) { facts ->
        val server = facts.server
        if (server.kind.isProxy) proxyVersion(server, anchors.velocity) else gameVersion(facts, anchors)
    }

    private fun proxyVersion(server: ServerFacts, tested: TestedAnchors.Anchor): List<Finding> {
        val running = server.proxyVersion ?: return emptyList()
        val runningMajor = Versions.numeric(running)?.first() ?: return emptyList()
        val testedMajor = Versions.numeric(tested.version)?.first() ?: return emptyList()
        return when {
            runningMajor != testedMajor -> listOf(
                Finding(
                    "SD102",
                    Severity.WARNING,
                    "Velocity $running is a different major version from the $tested.version Sculk was tested on.",
                    "Run Velocity ${tested.version} (build ${tested.build}) or a newer $testedMajor.x release.",
                    kind = "proxy-other-major",
                ),
            )

            Versions.compare(running, tested.version) < 0 -> listOf(
                Finding(
                    "SD102",
                    Severity.WARNING,
                    "Velocity $running is older than the ${tested.version} Sculk was tested on.",
                    "Update Velocity to ${tested.version} (build ${tested.build}) or newer.",
                    kind = "proxy-older",
                ),
            )

            else -> emptyList()
        }
    }

    private fun gameVersion(facts: RuntimeFacts, anchors: TestedAnchors): List<Finding> {
        val server = facts.server
        val minecraft = server.minecraft ?: return listOf(
            Finding(
                "SD102",
                Severity.WARNING,
                "The server's Minecraft version could not be read from ${server.brand}.",
                "Run a Paper, Folia or Canvas build that reports its version through ServerBuildInfo.",
                kind = "version-unreadable",
            ),
        )
        val tested = when (server.kind) {
            PlatformInfo.Kind.FOLIA -> listOf(anchors.folia)
            PlatformInfo.Kind.CANVAS -> listOf(anchors.canvas)
            else -> anchors.paper
        }
        val label = server.kind.name.lowercase().replaceFirstChar(Char::uppercaseChar)
        val testedList = tested.joinToString { "${it.version} (build ${it.build})" }
        val newest = tested.mapNotNull { parse(it.version) }.maxOrNull()
        return buildList {
            val floor = parse(TestedAnchors.FLOOR)
            when {
                floor != null && minecraft < floor -> add(
                    Finding(
                        "SD102",
                        Severity.ERROR,
                        "$label $minecraft is older than ${TestedAnchors.FLOOR}, the oldest version Sculk supports.",
                        "Update the server to $label ${TestedAnchors.FLOOR} or newer; Sculk has no fallback below it.",
                        kind = "below-floor",
                    ),
                )

                newest != null && minecraft > newest -> add(
                    Finding(
                        "SD102",
                        Severity.WARNING,
                        "$label $minecraft is newer than any version Sculk ${anchors.sculkVersion} was tested on ($testedList).",
                        "Update Sculk to a release tested on $minecraft, or run $label $newest until one exists.",
                        kind = "newer-than-tested",
                    ),
                )

                else -> {
                    val anchor = tested.firstOrNull { parse(it.version) == minecraft }
                    val build = server.build
                    if (anchor == null) {
                        add(
                            Finding(
                                "SD102",
                                Severity.INFO,
                                "$label $minecraft is in Sculk's supported range but is not one of its tested anchors ($testedList).",
                                "Prefer a tested anchor; on another version Sculk relies on capability probes alone.",
                                kind = "untested-version",
                            ),
                        )
                    } else if (build != null && build < anchor.build) {
                        add(
                            Finding(
                                "SD102",
                                Severity.INFO,
                                "$label $minecraft build $build is older than build ${anchor.build}, the one Sculk was tested on.",
                                "Update $label to build ${anchor.build} or newer.",
                                kind = "older-build",
                            ),
                        )
                    }
                }
            }
            facts.plugin.apiVersion?.let(::parse)?.takeIf { minecraft < it }?.let { declared ->
                add(
                    Finding(
                        "SD102",
                        Severity.ERROR,
                        "${facts.plugin.name} declares api-version $declared, newer than the server's $minecraft.",
                        "Update the server to $declared or newer, or install a compatible plugin release.",
                        subject = facts.plugin.name,
                        kind = "api-version-too-new",
                    ),
                )
            }
            facts.options.supportedMinecraft?.takeIf { minecraft !in it }?.let { range ->
                add(
                    Finding(
                        "SD102",
                        Severity.ERROR,
                        "${facts.plugin.name} supports Minecraft ${range.start} to ${range.endInclusive}; the server runs $minecraft.",
                        "Run the server on a version from ${range.start} to ${range.endInclusive}.",
                        subject = facts.plugin.name,
                        kind = "outside-supported-range",
                    ),
                )
            }
        }
    }

    private fun parse(version: String): MinecraftVersion? = MinecraftVersion.parse(version).getOrNull()

    /** SD103: a plugin on a regionized server says it is safe there. */
    public val foliaSupported: DoctorCheck<RuntimeFacts> = check(
        "SD103",
        "folia-supported",
        "Folia and Canvas tick regions on separate threads; a plugin that has not declared support may touch the world unsafely.",
    ) { facts ->
        if (!facts.server.kind.isRegionized || facts.plugin.foliaSupported) return@check emptyList()
        listOf(
            Finding(
                "SD103",
                Severity.ERROR,
                "${facts.server.brand} is regionized, but ${facts.plugin.name} does not set folia-supported.",
                "Install a version of ${facts.plugin.name} that supports ${facts.server.brand}, or run it on Paper.",
                subject = facts.plugin.name,
            ),
        )
    }

    /** SD104: plugins that expose unrelocated Sculk or Kotlin agree on the version. */
    public val sharedRuntimes: DoctorCheck<RuntimeFacts> = check(
        "SD104",
        "shared-runtimes",
        "Two unrelocated copies of Sculk or Kotlin at different versions break any plugin that reaches the other's classes.",
    ) { facts ->
        val enabled = facts.plugins.filter { it.enabled }
        listOfNotNull(
            mismatch("Sculk", enabled.mapNotNull { plugin -> plugin.sculkVersion?.let { plugin.name to it } }),
            mismatch("Kotlin", enabled.mapNotNull { plugin -> plugin.kotlinVersion?.let { plugin.name to it } }),
        )
    }

    private fun mismatch(library: String, copies: List<Pair<String, String>>): Finding? {
        val known = copies.filter { it.second != InstalledPlugin.UNKNOWN }
        if (known.map { it.second }.distinct().size < 2) return null
        val listing = known.groupBy({ it.second }, { it.first }).entries
            .sortedWith { a, b -> Versions.compare(a.key, b.key) }
            .joinToString("; ") { (version, plugins) -> "$version in ${plugins.sorted().joinToString()}" }
        return Finding(
            "SD104",
            Severity.WARNING,
            "Plugins on this server expose unrelocated $library at different versions: $listing.",
            "Relocate $library when shading (packaging SHADE does), or align the plugins on one version.",
            subject = library,
            audience = FindingAudience.DEVELOPER,
        )
    }

    /** SD105: every Sculk module this plugin carries comes from the same release. */
    public val moduleVersions: DoctorCheck<RuntimeFacts> = check(
        "SD105",
        "module-versions",
        "Sculk modules from different releases in one plugin fail with NoSuchMethodError or LinkageError.",
    ) { facts ->
        val versions = facts.modules.groupBy({ it.version }, { it.module })
        if (versions.size < 2) return@check emptyList()
        val majority = versions.maxByOrNull { it.value.size }?.key
        val core = facts.modules.firstOrNull { it.module == CORE_MODULE }?.version ?: majority
        val listing = versions.entries.sortedWith { a, b -> Versions.compare(a.key, b.key) }
            .joinToString("; ") { (version, modules) -> "$version: ${modules.distinct().sorted().joinToString()}" }
        listOf(
            Finding(
                "SD105",
                Severity.ERROR,
                "${facts.plugin.name} carries Sculk modules from ${versions.size} releases ($listing).",
                "Import sculk-bom (or apply the Sculk Gradle plugin) so every module resolves to $core.",
                subject = facts.plugin.name,
                audience = FindingAudience.DEVELOPER,
            ),
        )
    }

    /** SD106: a plugin that uses packets has a backend to send them through. */
    public fun packetBackend(anchors: TestedAnchors): DoctorCheck<RuntimeFacts> = check(
        "SD106",
        "packet-backend",
        "Packet features report UnsupportedCapability unless a backend module and its plugin are both present.",
    ) { facts ->
        val modules = facts.modules.map { it.module }.toSet()
        val usesPackets = facts.options.packetsRequired || modules.any { it == "sculk-packets-api" || it.endsWith("-packets") }
        if (!usesPackets) return@check emptyList()
        val backends = Integrations.PACKET_BACKENDS
        val ready = backends.filter { it.module in modules && Integrations.installed(it, facts.plugins)?.enabled == true }
        if (ready.isNotEmpty()) return@check emptyList()
        val severity = if (facts.options.packetsRequired) Severity.ERROR else Severity.WARNING
        val shaded = backends.filter { it.module in modules }
        val primary = backends.first()
        val tested = anchors.testedVersionOf(primary.plugins.first()) ?: "the tested version"
        val (message, fix) = if (shaded.isEmpty()) {
            "${facts.plugin.name} uses packet features but carries no packet backend module." to
                "Add sculk-packets-packetevents (and optionally sculk-packets-protocollib) to the plugin."
        } else {
            "${facts.plugin.name} uses packet features, but no backend plugin is enabled (${shaded.joinToString {
                it.plugins.first()
            }})." to
                "Install ${primary.plugins.first()} $tested or newer."
        }
        val kind = if (shaded.isEmpty()) "no-backend-module" else "no-backend-plugin"
        val audience = if (shaded.isEmpty()) FindingAudience.DEVELOPER else FindingAudience.SERVER_OWNER
        listOf(Finding("SD106", severity, message, fix, kind = kind, audience = audience))
    }

    /**
     * SD107: every integration module the plugin carries finds its plugin, at a tested version. An absent plugin is a
     * warning, an error when required, and a note when optional ([DoctorOptions.optionalIntegrations], or listed as an
     * optional dependency in the plugin's metadata).
     */
    public fun integrations(anchors: TestedAnchors): DoctorCheck<RuntimeFacts> = check(
        "SD107",
        "integrations",
        "An integration whose plugin is missing returns MissingIntegration; one older than Sculk tested may lack API.",
    ) { facts ->
        val modules = facts.modules.map { it.module }.toSet()
        buildList {
            facts.options.requiredIntegrations.filterNot(modules::contains).sorted().forEach { module ->
                add(
                    Finding(
                        "SD107",
                        Severity.ERROR,
                        "${facts.plugin.name} requires $module, but the module is not on its class path.",
                        "Shade $module into the plugin; integrations cannot be loaded by the server's library loader.",
                        subject = module,
                        kind = "module-missing",
                        audience = FindingAudience.DEVELOPER,
                    ),
                )
            }
            Integrations.ALL.filter { it.module in modules }.forEach { integration ->
                val required = integration.module in facts.options.requiredIntegrations
                val severity = if (required) Severity.ERROR else Severity.WARNING
                val plugin = Integrations.installed(integration, facts.plugins)
                val names = integration.plugins.joinToString(" or ")
                when {
                    plugin == null && !integration.packetBackend && !required && optional(integration, facts) -> add(
                        Finding(
                            "SD107",
                            Severity.INFO,
                            "${integration.module} is present and $names is not installed; ${facts.plugin.name} does without it.",
                            "Nothing to do. Install $names to use what ${integration.module} adds.",
                            subject = integration.module,
                            kind = "integration-optional",
                        ),
                    )

                    plugin == null && !integration.packetBackend -> add(
                        Finding(
                            "SD107",
                            severity,
                            "${integration.module} is present, but $names is not installed.",
                            "Install $names, or leave ${integration.module} out if the plugin does not need it.",
                            subject = integration.module,
                            kind = "integration-absent",
                        ),
                    )

                    plugin != null && !plugin.enabled -> add(
                        Finding(
                            "SD107",
                            severity,
                            "${plugin.name} ${plugin.version} is installed but not enabled, so ${integration.module} cannot use it.",
                            "Read the startup log for why ${plugin.name} did not enable.",
                            subject = integration.module,
                            kind = "integration-disabled",
                        ),
                    )

                    plugin != null -> anchors.testedVersionOf(plugin.name)?.let { tested ->
                        val range = Versions.testedRange(tested)
                        when {
                            Versions.compare(plugin.version, tested) < 0 -> add(
                                Finding(
                                    "SD107",
                                    Severity.WARNING,
                                    "${plugin.name} ${plugin.version} is older than $tested; ${integration.module} was tested with $range.",
                                    "Update ${plugin.name} to $tested or newer.",
                                    subject = integration.module,
                                    kind = "integration-older",
                                ),
                            )

                            Versions.newerMajor(plugin.version, tested) -> add(
                                Finding(
                                    "SD107",
                                    Severity.WARNING,
                                    "${plugin.name} ${plugin.version} is a newer major version than ${integration.module} was tested " +
                                        "with ($range); its API may have changed.",
                                    "If ${integration.module} reports IncompatibleIntegration, install ${plugin.name} $tested " +
                                        "or update the plugin that uses it.",
                                    subject = integration.module,
                                    kind = "integration-newer-major",
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    // Optional when the author said so, or when the plugin's metadata lists one of the integration's plugins as optional.
    private fun optional(integration: Integrations.Integration, facts: RuntimeFacts): Boolean =
        integration.module in facts.options.optionalIntegrations ||
            integration.plugins.any { name -> facts.plugin.optionalDependencies.any { it.equals(name, ignoreCase = true) } }

    /** SD108: every plugin jar in the plugins folder loaded. */
    public val unloadedPlugins: DoctorCheck<RuntimeFacts> = check(
        "SD108",
        "unloaded-plugins",
        "A plugin whose libraries could not be downloaded, or whose dependencies are missing, is silently absent.",
    ) { facts ->
        facts.unloadedPlugins.map { jar ->
            val who = jar.name?.let { "${jar.file} ($it)" } ?: jar.file
            val libraries = if (jar.libraries > 0) " It asks the server to download ${jar.libraries} libraries." else ""
            Finding(
                "SD108",
                Severity.WARNING,
                "$who is in the plugins folder but did not load.$libraries",
                "Read the startup log for ${jar.name ?: jar.file}: a library download, a missing dependency or bad metadata stops a plugin loading.",
                subject = jar.file,
            )
        }
    }

    /**
     * SD110: the plugin's command trees guard what they should. A word that destroys or reloads
     * something, such as `reset` or `reload`, needs a permission on its path, and asks for
     * confirmation when it destroys; a branch with nothing to run is a declaration slip.
     */
    public val commandTree: DoctorCheck<RuntimeFacts> = check(
        "SD110",
        "command-tree",
        "Commands that reset, delete or reload anything need a permission, and destructive ones a confirmation.",
    ) { facts ->
        facts.commands.flatMap { spec -> CommandAudit.findings(spec) }
    }

    /** SD109: the server logged nothing about this plugin's use of deprecated, experimental or legacy API. */
    public val loggedWarnings: DoctorCheck<RuntimeFacts> = check(
        "SD109",
        "server-warnings",
        "The server warns at startup about deprecated, experimental and legacy API use; each warning is a future break.",
    ) { facts ->
        val lines = facts.loggedWarnings
        val shown = lines.take(WARNING_LINES).map { line ->
            Finding(
                "SD109",
                Severity.WARNING,
                "The server logged: ${Redactor.default.text(line)}",
                "Move off the API the warning names, or set an api-version the server accepts.",
                kind = "logged",
                audience = FindingAudience.DEVELOPER,
            )
        }
        val rest = lines.size - shown.size
        if (rest <= 0) {
            shown
        } else {
            shown + Finding(
                "SD109",
                Severity.WARNING,
                "The server logged $rest more such lines.",
                "Read logs/latest.log for every line.",
                kind = "logged-more",
                audience = FindingAudience.DEVELOPER,
            )
        }
    }
}
