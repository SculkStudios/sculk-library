package studio.sculk.gradle

import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency

/**
 * The one list of published Sculk libraries, read from the build rather than kept by hand: a project
 * is a library exactly when it applies `sculk.publish`. The BOM, the catalog and `sculk-paper-all`
 * apply only `sculk.publish-base`, so none of them lists itself or another aggregate (ADR-0048).
 *
 * Every function reads other projects' plugins and dependencies, so call them only from
 * [whenAllProjectsEvaluated].
 */
object PublishedModules {
    const val LIBRARY_PLUGIN = "sculk.publish"

    // What every Paper server provides itself: the Paper API and the Adventure it bundles. A module that
    // compiles against anything else needs another plugin, a driver or a library the author chooses.
    private val PAPER_PROVIDED_GROUPS = setOf("io.papermc.paper", "net.kyori")

    /** Published libraries, sorted by name. */
    fun libraries(root: Project): List<Project> =
        root.subprojects.filter { it.pluginManager.hasPlugin(LIBRARY_PLUGIN) }.sortedBy { it.name }

    /**
     * Libraries that run on a plain Paper or Folia server with nothing else installed, which is what
     * `sculk-paper-all` aggregates. A library is out when it is a test kit or build-time only, when it compiles against a
     * library or plugin API the Paper server does not provide (Velocity, Canvas, plugin integrations,
     * packet backends, SQL drivers, Lettuce, Ktor, JDA), or when a Sculk module it depends on is out.
     */
    fun paperSide(root: Project): List<Project> {
        val libraries = libraries(root)
        val verdicts = mutableMapOf<Project, Boolean>()

        fun include(project: Project): Boolean = verdicts.getOrPut(project) {
            val own = !project.name.startsWith("sculk-testkit") && !project.isBuildTimeOnly() &&
                project.declared("compileOnly").filterIsInstance<ExternalModuleDependency>()
                    .all { it.group in PAPER_PROVIDED_GROUPS }
            own && project.sculkDependencies().all(::include)
        }
        return libraries.filter(::include)
    }

    /** The Velocity provider plugin; a library in the BOM, but it carries the modules [velocitySide] lists rather than being one. */
    const val VELOCITY_RUNTIME = "sculk-velocity-runtime"

    // What every Velocity proxy provides itself: the Velocity API and the Adventure it bundles.
    private val VELOCITY_PROVIDED_GROUPS = setOf("com.velocitypowered", "net.kyori")

    /**
     * Libraries that run on a Velocity proxy with nothing else installed, which is what `sculk-velocity-runtime`
     * carries. The rule mirrors [paperSide]: a library is out when it is a test kit or build-time only, when it compiles against
     * anything but the Velocity API and Adventure (Paper, plugin integrations, SQL drivers, Lettuce, Ktor, JDA),
     * or when a Sculk module it depends on is out.
     */
    fun velocitySide(root: Project): List<Project> {
        val libraries = libraries(root).filter { it.name != VELOCITY_RUNTIME }
        val verdicts = mutableMapOf<Project, Boolean>()

        fun include(project: Project): Boolean = verdicts.getOrPut(project) {
            val own = !project.name.startsWith("sculk-testkit") && !project.isBuildTimeOnly() &&
                project.declared("compileOnly").filterIsInstance<ExternalModuleDependency>()
                    .all { it.group in VELOCITY_PROVIDED_GROUPS }
            own && project.sculkDependencies().all(::include)
        }
        return libraries.filter(::include)
    }

    /**
     * The catalog alias of a published module: its name without `sculk-`, in camel case
     * (`sculk-commands-paper` is `commandsPaper`). Dashes would make `commands` both a library and a
     * group of `commands-paper`, which Gradle's accessors only reach through `asProvider()`.
     */
    fun catalogAlias(moduleName: String): String =
        moduleName.removePrefix("sculk-").split('-').mapIndexed { index, part ->
            if (index == 0) part else part.replaceFirstChar(Char::uppercaseChar)
        }.joinToString("")

    /**
     * One tab-separated line per library: its name, the groups it compiles against without shipping, and
     * the Sculk modules it depends on. `sculk-tooling-core` embeds this table, and the author tooling derives
     * each module's platform and whether it may be loaded by a server's library loader from it (ADR-0049),
     * so the rule lives in one place and the facts come from the build.
     */
    fun moduleTable(root: Project): String = libraries(root).joinToString("\n", postfix = "\n") { module ->
        val provided = module.declared("compileOnly").filterIsInstance<ExternalModuleDependency>().mapNotNull { it.group }.toSortedSet()
        val sculk = module.sculkDependencies().map { it.name }.toSortedSet()
        listOf(module.name, provided.joinToString(","), sculk.joinToString(",")).joinToString("\t")
    }

    // The codegen annotations are source-retained: a plugin compiles against them and never loads them.
    private fun Project.isBuildTimeOnly(): Boolean = name.startsWith("sculk-codegen-")

    private fun Project.declared(configuration: String) =
        configurations.findByName(configuration)?.dependencies.orEmpty()

    private fun Project.sculkDependencies(): List<Project> =
        listOf("api", "implementation", "runtimeOnly").flatMap { declared(it) }.filterIsInstance<ProjectDependency>()
            .map { rootProject.project(it.path) }
}

/** Runs [action] once every project's build script has run, which [PublishedModules] needs. */
fun Project.whenAllProjectsEvaluated(action: () -> Unit) {
    gradle.projectsEvaluated { action() }
}
