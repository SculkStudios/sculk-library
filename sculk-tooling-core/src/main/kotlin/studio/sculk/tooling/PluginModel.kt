package studio.sculk.tooling

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import java.io.Serializable

/** Which metadata file a plugin ships and which server or proxy loads it. */
@SculkStable
public enum class PluginFlavour(
    /** The metadata file at the root of the plugin jar. */
    public val metadataFile: String,
) {
    /** A Bukkit-style plugin: `plugin.yml`, loaded by Paper, Folia and Canvas. */
    BUKKIT("plugin.yml"),

    /** A Paper plugin: `paper-plugin.yml`, with an isolated class loader and an optional bootstrapper. */
    PAPER("paper-plugin.yml"),

    /** A Velocity proxy plugin: `velocity-plugin.json`. */
    VELOCITY("velocity-plugin.json"),
}

/** How the libraries a plugin needs reach the server. */
@SculkStable
public enum class Packaging {
    /**
     * The server downloads libraries from a Maven Central mirror at startup: `libraries` in `plugin.yml`, or a
     * generated `PluginLoader` for a Paper plugin. Modules that link against another plugin are shaded anyway.
     */
    LIBRARY_LOADER,

    /** Every library is shaded into the jar and relocated under the plugin's own package. */
    SHADE,

    /**
     * Velocity only: Kotlin, kotlinx and the Sculk modules `sculk-velocity-runtime` carries come from that plugin,
     * installed once on the proxy, and the plugin declares a dependency on it. Nothing it carries is in the jar or
     * relocated; other libraries are shaded unrelocated.
     */
    @SculkExperimental
    VELOCITY_RUNTIME,
}

/** When a dependency loads relative to this plugin, in Paper's terms. */
@SculkStable
public enum class LoadOrder {
    /** The dependency loads before this plugin. */
    BEFORE,

    /** The dependency loads after this plugin. */
    AFTER,

    /** No order is declared. */
    OMIT,
}

/** Another plugin this plugin depends on. Serializable so build tools can use it as a task input. */
@SculkInternal
public data class PluginDependency(
    val name: String,
    val required: Boolean = true,
    val load: LoadOrder = LoadOrder.OMIT,
    val joinClasspath: Boolean = true,
    val bootstrap: Boolean = false,
) : Serializable {
    private companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** Everything a metadata file states. [libraries] are `group:artifact:version` coordinates. */
@SculkInternal
public data class PluginMetadata(
    val flavour: PluginFlavour,
    val name: String,
    val version: String,
    val main: String,
    val id: String? = null,
    val apiVersion: String? = null,
    val description: String? = null,
    val authors: List<String> = emptyList(),
    val website: String? = null,
    val foliaSupported: Boolean = false,
    val bootstrapper: String? = null,
    val loader: String? = null,
    val dependencies: List<PluginDependency> = emptyList(),
    val libraries: List<String> = emptyList(),
) : Serializable {
    private companion object {
        private const val serialVersionUID: Long = 1L
    }
}
