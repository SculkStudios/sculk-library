package studio.sculk.tooling

import studio.sculk.annotation.SculkInternal

/** What stops the server's library loader from fetching a plugin's libraries: [errors] fail the build, [warnings] are reported. */
@SculkInternal
public data class LibraryFindings(val errors: List<String>, val warnings: List<String>)

/**
 * Checks the libraries a plugin asks the server to load against what its loader can fetch. `libraries:` in
 * `plugin.yml` is downloaded from Paper's Maven Central mirror only and never relocated; a generated Paper loader
 * reads Central and the repositories the author adds. Neither can load a project or a file.
 */
@SculkInternal
public object LibraryLoading {
    private val TIMESTAMPED_SNAPSHOT = Regex("""-\d{8}\.\d{6}-\d+$""")

    /**
     * [libraries] are Maven Resolver coordinates; [notModules] names every library that is not a Maven
     * artifact at all, such as a project or a file; [extraRepositories] says whether the author added repositories
     * for the loader. Fixes are worded for [tool].
     */
    public fun check(
        flavour: PluginFlavour,
        libraries: List<String>,
        notModules: List<String>,
        extraRepositories: Boolean,
        tool: BuildTool,
    ): LibraryFindings {
        if (flavour == PluginFlavour.VELOCITY) return LibraryFindings(emptyList(), emptyList())
        val shade = when (tool) {
            BuildTool.GRADLE -> "move it from sculkLibrary to implementation, which shades it"
            BuildTool.MAVEN -> "shade it with maven-shade-plugin instead"
        }
        val errors = buildList {
            notModules.forEach { add("$it is not a Maven artifact, so the server cannot download it: $shade.") }
            if (flavour == PluginFlavour.BUKKIT && extraRepositories) {
                val setting = if (tool == BuildTool.GRADLE) "libraryRepository" else "<libraryRepositories>"
                add(
                    "plugin.yml libraries come from Maven Central only, so $setting has no effect on a BUKKIT plugin: " +
                        "use the PAPER flavour, whose generated loader reads extra repositories, or shade what is not on Central.",
                )
            }
        }
        val warnings = if (flavour == PluginFlavour.PAPER && extraRepositories) {
            emptyList()
        } else {
            libraries.filter(::isSnapshot).map { coordinates ->
                "$coordinates is a snapshot and Maven Central has none, so the server will fail to download it: " +
                    "load a release, or use packaging SHADE while you build against snapshots."
            }
        }
        return LibraryFindings(errors, warnings)
    }

    /** Whether the last segment of the Maven coordinates is a snapshot, written as `-SNAPSHOT` or timestamped. */
    public fun isSnapshot(coordinates: String): Boolean {
        val version = coordinates.split(':').takeIf { it.size >= 3 }?.last() ?: return false
        return version.endsWith("-SNAPSHOT") || TIMESTAMPED_SNAPSHOT.containsMatchIn(version)
    }
}
