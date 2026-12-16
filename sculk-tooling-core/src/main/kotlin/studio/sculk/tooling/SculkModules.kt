package studio.sculk.tooling

import studio.sculk.annotation.SculkInternal

/**
 * A published Sculk module as the author tooling sees it: the groups it compiles against without shipping
 * ([provided]) and the Sculk modules it depends on.
 */
@SculkInternal
public data class SculkModule(val name: String, val provided: Set<String>, val dependencies: Set<String>)

/** Where a Sculk module can run. */
@SculkInternal
public enum class ModulePlatform { ANY, PAPER, CANVAS, VELOCITY }

/**
 * Every Sculk module published at this tooling's version, read from the table the Sculk build embeds
 * (`PublishedModules.moduleTable`). The classification rules live here and nowhere else.
 */
@SculkInternal
public class SculkModules(modules: Collection<SculkModule>) {
    private val byName: Map<String, SculkModule> = modules.associateBy { it.name }

    /** Every module, by name. */
    public val names: Set<String> get() = byName.keys

    /** The module with this name, with or without the `sculk-` prefix; null when Sculk has none by that name. */
    public fun find(name: String): SculkModule? = byName[artifactName(name)]

    /**
     * Whether the module must be inside the plugin jar: it, or a Sculk module it needs, links against an API
     * another plugin provides, which Paper's library class loader cannot see.
     */
    public fun mustShade(name: String): Boolean {
        val module = find(name) ?: return false
        val ownPluginApi =
            module.provided.any { group -> !ProvidedApis.isServerGroup(group) && ProvidedApis.ALL.any { it.matchesGroup(group) } }
        return ownPluginApi || module.dependencies.any(::mustShade)
    }

    /** Where the module can run, inherited from the Sculk modules it needs. */
    public fun platform(name: String): ModulePlatform {
        val module = find(name) ?: return ModulePlatform.ANY
        val own = when {
            module.provided.any { it.startsWith("io.canvasmc") } -> ModulePlatform.CANVAS
            module.provided.any { it.startsWith("io.papermc") } -> ModulePlatform.PAPER
            module.provided.any { it.startsWith("com.velocitypowered") } -> ModulePlatform.VELOCITY
            else -> ModulePlatform.ANY
        }
        return (module.dependencies.map(::platform) + own).maxByOrNull { it.ordinal } ?: own
    }

    /**
     * The modules `sculk-velocity-runtime` carries, with every Sculk module they need; empty when this table
     * predates the runtime.
     */
    public fun velocityRuntime(): Set<String> {
        val carried = mutableSetOf<String>()
        fun visit(name: String) {
            if (carried.add(name)) find(name)?.dependencies?.forEach(::visit)
        }
        find(VELOCITY_RUNTIME)?.dependencies?.forEach(::visit)
        return carried
    }

    /** Whether the module is a test kit, which belongs in test scope only. */
    public fun isTestKit(name: String): Boolean = artifactName(name).startsWith("sculk-testkit")

    /** Whether the module is only compiled against, never run: the source-retained code generation annotations and their processor. */
    public fun isBuildTimeOnly(name: String): Boolean = artifactName(name).startsWith("sculk-codegen-")

    /**
     * Why each of [requested] cannot be used in a plugin of [flavour]: unknown names, test kits, and modules
     * for another platform. Empty when every module fits.
     */
    public fun problems(flavour: PluginFlavour, requested: Collection<String>): List<String> = requested.mapNotNull { name ->
        val artifact = artifactName(name)
        when {
            // The processor is published apart from the module table, so this comes before the lookup.
            isBuildTimeOnly(name) -> "$artifact is used at build time only; enable it with sculk { codegen() } instead."

            find(name) == null -> "There is no Sculk module named '$name'."

            isTestKit(name) -> "$artifact is a test kit; add it to testImplementation instead."

            artifact == VELOCITY_RUNTIME ->
                "$artifact is the proxy's shared Sculk plugin, not a library; set packaging VELOCITY_RUNTIME to depend on it."

            flavour == PluginFlavour.VELOCITY && platform(name) in setOf(ModulePlatform.PAPER, ModulePlatform.CANVAS) ->
                "$artifact runs on Paper, not on a Velocity proxy."

            flavour != PluginFlavour.VELOCITY && platform(name) == ModulePlatform.VELOCITY ->
                "$artifact runs on a Velocity proxy, not on Paper."

            else -> null
        }
    }

    @SculkInternal
    public companion object {
        private const val RESOURCE = "/studio/sculk/tooling/modules.tsv"
        private const val PREFIX = "sculk-"

        /** The module that is the shared Sculk plugin on a Velocity proxy. */
        public const val VELOCITY_RUNTIME: String = "sculk-velocity-runtime"

        /** The artifact name for a short or full module name: `commands-paper` is `sculk-commands-paper`. */
        public fun artifactName(name: String): String = if (name.startsWith(PREFIX)) name else PREFIX + name

        /** Parses the tab-separated table: name, provided groups, Sculk dependencies. */
        public fun parse(table: String): SculkModules = SculkModules(
            table.lineSequence().filter { it.isNotBlank() }.map { line ->
                val columns = line.split('\t')
                fun set(index: Int) = columns.getOrElse(index) { "" }.split(',').filter { it.isNotBlank() }.toSet()
                SculkModule(columns[0], set(1), set(2))
            }.toList(),
        )

        /** The table embedded in this artifact. */
        public fun bundled(): SculkModules {
            val stream = SculkModules::class.java.getResourceAsStream(RESOURCE)
                ?: error("The Sculk module table $RESOURCE is missing from sculk-tooling-core.")
            return parse(stream.use { it.readBytes().toString(Charsets.UTF_8) })
        }
    }
}
