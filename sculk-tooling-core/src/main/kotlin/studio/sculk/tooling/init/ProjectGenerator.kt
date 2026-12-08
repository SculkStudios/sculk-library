package studio.sculk.tooling.init

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.ModulePlatform
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.SculkModules
import java.util.Properties

/** What a generated project runs on (ADR-0060). */
@SculkInternal
public enum class ProjectPlatform(
    /** The value the `--platform` option takes. */
    public val id: String,
) {
    /** One Paper plugin. */
    PAPER("paper"),

    /** One Paper plugin that declares `folia-supported` and so loads on Folia and Canvas too. */
    FOLIA("folia"),

    /** One Velocity plugin. */
    VELOCITY("velocity"),

    /** A Paper plugin and a Velocity plugin in one build, as the `paper` and `velocity` projects. */
    NETWORK("network"),
    ;

    internal val hasPaper: Boolean get() = this != VELOCITY
    internal val hasVelocity: Boolean get() = this == VELOCITY || this == NETWORK

    @SculkInternal
    public companion object {
        /** The platform whose [id] is [id], or null. */
        public fun of(id: String): ProjectPlatform? = entries.firstOrNull { it.id == id.lowercase() }
    }
}

/** Which metadata file a generated Paper plugin carries. */
@SculkInternal
public enum class PaperMetadata(
    /** The value the `--metadata` option takes. */
    public val id: String,
    internal val flavour: PluginFlavour,
) {
    /** `paper-plugin.yml`, with the generated library loader. */
    PAPER_PLUGIN("paper-plugin", PluginFlavour.PAPER),

    /** `plugin.yml`, with its `libraries` list. */
    PLUGIN_YML("plugin-yml", PluginFlavour.BUKKIT),
    ;

    @SculkInternal
    public companion object {
        /** The metadata whose [id] is [id], or null. */
        public fun of(id: String): PaperMetadata? = entries.firstOrNull { it.id == id.lowercase() }
    }
}

/**
 * What to generate. [name] is the plugin's name and the prefix of its main class; [group] is the Maven group and,
 * with the lower-cased name, the default [packageName]. [modules] are Sculk modules beyond the platform's own.
 */
@SculkInternal
public data class ProjectOptions(
    val name: String,
    val group: String,
    val platform: ProjectPlatform = ProjectPlatform.PAPER,
    val metadata: PaperMetadata = PaperMetadata.PAPER_PLUGIN,
    val packageName: String = "$group.${name.lowercase()}",
    val modules: Set<String> = emptySet(),
    val tests: Boolean = true,
    val ci: Boolean = true,
)

/** The versions a generated project pins; [bundled] holds the ones this Sculk release was built and tested with. */
@SculkInternal
public data class GeneratorVersions(
    val sculk: String,
    val kotlin: String,
    val paperApi: String,
    val velocityApi: String,
    val junit: String,
    val foojay: String,
) {
    @SculkInternal
    public companion object {
        private const val RESOURCE = "/studio/sculk/tooling/init/versions.properties"

        /** The versions embedded in this artifact by the Sculk build. */
        public fun bundled(): GeneratorVersions {
            val stream = GeneratorVersions::class.java.getResourceAsStream(RESOURCE)
                ?: error("The generator versions $RESOURCE are missing from sculk-tooling-core.")
            val properties = Properties().apply { stream.use(::load) }
            fun value(key: String) = properties.getProperty(key) ?: error("$RESOURCE has no $key.")
            return GeneratorVersions(
                value("sculk"),
                value("kotlin"),
                value("paperApi"),
                value("velocityApi"),
                value("junit"),
                value("foojay"),
            )
        }
    }
}

/** A generated project: file contents by path relative to the project directory, with `/` separators. */
@SculkInternal
public data class GeneratedProject(val files: Map<String, String>)

/**
 * Renders a new plugin project from the templates in this artifact (ADR-0060). Pure: it reads no files but its
 * own resources and writes nothing, so every front end (the Gradle `sculkInit` task, tests) shares it.
 */
@SculkInternal
public object ProjectGenerator {
    private val NAME = Regex("^[A-Za-z][A-Za-z0-9]{0,47}$")
    private val PACKAGE = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$")

    // Kotlin's hard keywords cannot be package segments without backticks.
    private val KEYWORDS = setOf(
        "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null",
        "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
    )

    private val PAPER_MODULES = listOf("sculk-paper", "sculk-commands-paper")
    private val VELOCITY_MODULES = listOf("sculk-velocity", "sculk-commands-velocity")
    private val PROXY_SIDE = setOf(ModulePlatform.ANY, ModulePlatform.VELOCITY)

    /**
     * The project [options] describe, or why it cannot be generated. Sculk comes from Maven Central, or from
     * [sculkRepository] first when one is given, such as a mirror or a staged release.
     */
    public fun generate(
        options: ProjectOptions,
        versions: GeneratorVersions = GeneratorVersions.bundled(),
        modules: SculkModules = SculkModules.bundled(),
        sculkRepository: String? = null,
    ): SculkResult<GeneratedProject> {
        validate(options, modules)?.let { return it }
        // The URL is written into a Kotlin string literal, which these characters could end or template.
        if (sculkRepository != null && (sculkRepository.isBlank() || sculkRepository.any { it in "\"\\$" || it < ' ' })) {
            return invalid("sculk.repository", "a repository URL such as https://repo.sculk.studio", sculkRepository)
        }
        val extra = options.modules.map(SculkModules::artifactName)
        val paperModules = (PAPER_MODULES + extra.filter { modules.platform(it) != ModulePlatform.VELOCITY }).distinct()
        val velocityModules = (VELOCITY_MODULES + extra.filter { modules.platform(it) in PROXY_SIDE }).distinct()
        val multi = options.platform == ProjectPlatform.NETWORK
        val className = if (options.name.endsWith("Plugin")) options.name else "${options.name}Plugin"
        val paperPackage = if (multi) "${options.packageName}.paper" else options.packageName
        val velocityPackage = if (multi) "${options.packageName}.velocity" else options.packageName
        val values = mapOf(
            "name" to options.name,
            "id" to options.name.lowercase(),
            "group" to options.group,
            "className" to className,
            "paperPackage" to paperPackage,
            "velocityPackage" to velocityPackage,
            "paperFlavour" to options.metadata.flavour.name,
            "metadataFile" to options.metadata.flavour.metadataFile,
            "folia" to (options.platform == ProjectPlatform.FOLIA).toString(),
            "paperModules" to paperModules.joinToString(", ") { "\"${it.removePrefix("sculk-")}\"" },
            "velocityModules" to velocityModules.joinToString(", ") { "\"${it.removePrefix("sculk-")}\"" },
            "sculkVersion" to versions.sculk,
            "sculkRepository" to sculkRepository.orEmpty(),
            "kotlinVersion" to versions.kotlin,
            "paperApi" to versions.paperApi,
            "velocityApi" to versions.velocityApi,
            "junitVersion" to versions.junit,
            "foojayVersion" to versions.foojay,
            "platform" to options.platform.id,
        )
        val flags = mapOf(
            "multi" to multi,
            "tests" to options.tests,
            "snapshot" to versions.sculk.endsWith("-SNAPSHOT"),
            "sculkRepository" to (sculkRepository != null),
            "paper" to options.platform.hasPaper,
            "velocity" to options.platform.hasVelocity,
            "folia" to (options.platform == ProjectPlatform.FOLIA),
        )
        val files = linkedMapOf<String, String>()
        fun add(path: String, template: String, overrides: Map<String, String> = emptyMap()) {
            files[path] = Templates.render(Templates.load(template), values + overrides, flags).trimEnd() + "\n"
        }
        add("settings.gradle.kts", "settings.gradle.kts.tmpl")
        add("gradle.properties", "gradle.properties.tmpl")
        add(".gitignore", "gitignore.tmpl")
        add("README.md", "README.md.tmpl")
        add("AGENTS.md", "AGENTS.md.tmpl", mapOf("agentRules" to AgentFiles.rules(versions.sculk)))
        files["CLAUDE.md"] = AgentFiles.claude()
        files[AgentFiles.CURSOR_RULE] = AgentFiles.cursorRule()
        if (options.ci) add(".github/workflows/build.yml", "build.yml.tmpl")
        if (multi) add("build.gradle.kts", "root.build.gradle.kts.tmpl")
        if (options.platform.hasPaper) {
            val dir = if (multi) "paper/" else ""
            val sources = paperPackage.replace('.', '/')
            val pkg = mapOf("package" to paperPackage)
            add("${dir}build.gradle.kts", "paper.build.gradle.kts.tmpl")
            add("${dir}src/main/kotlin/$sources/$className.kt", "PaperPlugin.kt.tmpl", pkg)
            add("${dir}src/main/kotlin/$sources/Commands.kt", "Commands.kt.tmpl", pkg)
            if (options.tests) add("${dir}src/test/kotlin/$sources/CommandsTest.kt", "CommandsTest.kt.tmpl", pkg)
        }
        if (options.platform.hasVelocity) {
            val dir = if (multi) "velocity/" else ""
            val sources = velocityPackage.replace('.', '/')
            val pkg = mapOf("package" to velocityPackage)
            add("${dir}build.gradle.kts", "velocity.build.gradle.kts.tmpl")
            add("${dir}src/main/kotlin/$sources/$className.kt", "VelocityPlugin.kt.tmpl", pkg)
            add("${dir}src/main/kotlin/$sources/Commands.kt", "Commands.kt.tmpl", pkg)
            if (options.tests) add("${dir}src/test/kotlin/$sources/CommandsTest.kt", "CommandsTest.kt.tmpl", pkg)
        }
        return SculkResult.success(GeneratedProject(files))
    }

    private fun validate(options: ProjectOptions, modules: SculkModules): SculkFailure? {
        if (!NAME.matches(options.name)) {
            return invalid("name", "a letter followed by up to 47 letters or digits, such as MyPlugin", options.name)
        }
        listOf("group" to options.group, "package" to options.packageName).forEach { (option, value) ->
            val segments = value.split('.')
            if (!PACKAGE.matches(value) || segments.any { it in KEYWORDS }) {
                return invalid(option, "lower-case dot-separated identifiers that are not Kotlin keywords, such as com.example", value)
            }
        }
        val flavours = buildList {
            if (options.platform.hasPaper) add(PluginFlavour.PAPER)
            if (options.platform.hasVelocity) add(PluginFlavour.VELOCITY)
        }
        val problems = options.modules.flatMap { module ->
            val each = flavours.map { modules.problems(it, listOf(module)) }
            // A two-platform build places a module on whichever side it fits; it is wrong only if it fits neither.
            if (each.any { it.isEmpty() }) emptyList() else each.first()
        }
        if (problems.isNotEmpty()) return invalid("modules", "Sculk modules for ${options.platform.id}", problems.joinToString(" "))
        return null
    }

    private fun invalid(option: String, expected: String, received: String) =
        SculkFailure.InvalidInput("--$option", expected, "'$received'")
}
