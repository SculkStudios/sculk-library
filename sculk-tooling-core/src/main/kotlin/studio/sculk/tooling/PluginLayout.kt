package studio.sculk.tooling

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.doctor.Relocation

/** The build tool a plugin is built with, so findings name the setting that fixes them in that tool. */
@SculkInternal
public enum class BuildTool { GRADLE, MAVEN }

/**
 * How a plugin's jar and libraries are laid out, the same for every build tool: what is
 * shaded, what the server loads, which packages are relocated and where the generated classes go.
 */
@SculkInternal
public object PluginLayout {
    /** The packages relocated when libraries are shaded: Sculk and the Kotlin it links against. */
    public val RELOCATED_PACKAGES: List<String> = listOf("studio.sculk", "kotlin", "kotlinx")

    /** The package of [mainClass], empty for a class in the default package. */
    public fun mainPackage(mainClass: String): String = mainClass.substringBeforeLast('.', "")

    /** The default generated Paper loader: [PaperLoaderSource.DEFAULT_SIMPLE_NAME] beside the main class. */
    public fun defaultLoaderClass(mainClass: String): String = qualified(mainPackage(mainClass), PaperLoaderSource.DEFAULT_SIMPLE_NAME)

    /** The default package shaded libraries are relocated under: `libs` beside the main class. */
    public fun defaultRelocationPrefix(mainClass: String): String = qualified(mainPackage(mainClass), "libs")

    /** The default packaging: Velocity has no library loader, so it always shades. */
    public fun defaultPackaging(flavour: PluginFlavour): Packaging =
        if (flavour == PluginFlavour.VELOCITY) Packaging.SHADE else Packaging.LIBRARY_LOADER

    /** Whether every library goes into the jar, relocated, rather than being loaded by the server or shared on the proxy. */
    public fun shadesEverything(flavour: PluginFlavour, packaging: Packaging): Boolean =
        packaging == Packaging.SHADE || (flavour == PluginFlavour.VELOCITY && packaging != Packaging.VELOCITY_RUNTIME)

    /** Whether Kotlin, kotlinx and Sculk come from the `sculk-velocity-runtime` plugin on the proxy. */
    public fun usesVelocityRuntime(flavour: PluginFlavour, packaging: Packaging): Boolean =
        flavour == PluginFlavour.VELOCITY && packaging == Packaging.VELOCITY_RUNTIME

    /** Why [packaging] cannot build a plugin of [flavour]; null when it can. */
    public fun packagingProblem(flavour: PluginFlavour, packaging: Packaging): String? =
        if (packaging == Packaging.VELOCITY_RUNTIME && flavour != PluginFlavour.VELOCITY) {
            "Packaging VELOCITY_RUNTIME is for Velocity plugins; a ${flavour.metadataFile} plugin uses LIBRARY_LOADER or SHADE."
        } else {
            null
        }

    /** The plugin id of `sculk-velocity-runtime`, which a plugin under [Packaging.VELOCITY_RUNTIME] depends on. */
    public const val VELOCITY_RUNTIME_ID: String = "sculk"

    /**
     * The jar entry naming the Sculk version a plugin under [Packaging.VELOCITY_RUNTIME] was built against, as
     * `sculk=<version>`; the runtime reports a dependent it is too old to serve. Must match `RuntimeRequirement`.
     */
    public const val VELOCITY_RUNTIME_REQUIREMENT: String = "META-INF/sculk/velocity-runtime.properties"

    /** The relocations applied when [shadesEverything]: each of [RELOCATED_PACKAGES] under [prefix]. */
    public fun relocations(prefix: String): List<Relocation> {
        require(prefix.isNotEmpty()) { "Shaded libraries need a relocation prefix; set the main class or the relocation prefix." }
        return RELOCATED_PACKAGES.map { Relocation(it, "$prefix.${it.substringAfterLast('.')}") }
    }

    /**
     * Whether the server's library loader may load the component `group:name`: not when the server already
     * provides it, and not for a Sculk module that links against another plugin's API, which the
     * plugin must shade instead.
     */
    public fun isLoadable(group: String, name: String, modules: SculkModules): Boolean =
        !ProvidedApis.isServerGroup(group) && !(group == SCULK_GROUP && modules.mustShade(name))

    /** The group every Sculk artifact is published under. */
    public const val SCULK_GROUP: String = "studio.sculk"

    private fun qualified(packageName: String, simpleName: String) = if (packageName.isEmpty()) simpleName else "$packageName.$simpleName"
}
