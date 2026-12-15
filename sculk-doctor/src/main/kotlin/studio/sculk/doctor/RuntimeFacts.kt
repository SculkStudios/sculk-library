package studio.sculk.doctor

import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandSpec
import studio.sculk.runtime.PlatformInfo
import studio.sculk.version.MinecraftVersion

/**
 * Everything the runtime checks read, collected once per run by a [FactSource]. Checks never touch the
 * server, the file system or a class loader themselves, so each one is a function of these values.
 */
@SculkExperimental
public data class RuntimeFacts(
    val server: ServerFacts,
    /** The plugin running the Doctor. */
    val plugin: PluginFacts,
    /** Every plugin the server or proxy has loaded, this one included. */
    val plugins: List<InstalledPlugin>,
    /** The Sculk modules this plugin's class loaders can see, each at the version it was built as. */
    val modules: List<ModuleCopy>,
    /** Plugin jars in the plugins folder that did not load. */
    val unloadedPlugins: List<UnloadedPlugin> = emptyList(),
    /** Lines the server logged about this plugin's use of deprecated, experimental or legacy API. */
    val loggedWarnings: List<String> = emptyList(),
    /** What the plugin author declared the plugin needs. */
    val options: DoctorOptions = DoctorOptions(),
    /** The commands the plugin registered through Sculk. */
    val commands: List<CommandSpec> = emptyList(),
)

/** The server or proxy, as detected when the plugin attached. */
@SculkExperimental
public data class ServerFacts(
    val kind: PlatformInfo.Kind,
    /** The brand and version text the server reports. */
    val brand: String,
    /** The Minecraft version; null on a proxy. */
    val minecraft: MinecraftVersion?,
    /** The server's build number, when it reports one. */
    val build: Int?,
    /** The proxy's own version, such as `4.3.1`; null on a game server. */
    val proxyVersion: String?,
    /** The feature version of the Java running the server. */
    val javaVersion: Int,
)

/** The plugin running the Doctor. */
@SculkExperimental
public data class PluginFacts(
    val name: String,
    val version: String,
    /** The oldest Java that can load the plugin's main class, read from its class-file version. */
    val classFileJava: Int,
    /** The `api-version` the plugin declares, or null without one (always null on Velocity). */
    val apiVersion: String?,
    /** Whether the plugin's metadata sets `folia-supported: true`. */
    val foliaSupported: Boolean,
    /**
     * The plugins its metadata lists as optional: `softdepend`, a `paper-plugin.yml` dependency with
     * `required: false` (the Gradle plugin's `pluginDependency { required = false }`), or an optional Velocity one.
     */
    val optionalDependencies: Set<String> = emptySet(),
)

/**
 * A plugin on the server, with the Sculk and Kotlin it exposes unrelocated: classes another plugin
 * could resolve, which is when two versions collide. Relocated copies are private and not listed.
 */
@SculkExperimental
public data class InstalledPlugin(
    val name: String,
    val version: String,
    val enabled: Boolean,
    /** The version of unrelocated Sculk the plugin shades or loads; null when it has none. */
    val sculkVersion: String? = null,
    /** The version of unrelocated Kotlin it shades or loads, [UNKNOWN] when shaded without one; null when none. */
    val kotlinVersion: String? = null,
) {
    @SculkExperimental
    public companion object {
        /** A copy that is present but whose version the jar does not record. */
        public const val UNKNOWN: String = "unknown"
    }
}

/** One Sculk module found on the plugin's class path. */
@SculkExperimental
public data class ModuleCopy(val module: String, val version: String)

/** A jar in the plugins folder whose plugin is not loaded. */
@SculkExperimental
public data class UnloadedPlugin(
    val file: String,
    /** The name its metadata declares, or null when the jar has no readable metadata. */
    val name: String?,
    /** How many libraries its metadata asks the server to download. */
    val libraries: Int = 0,
)

/**
 * What the plugin needs beyond what the Doctor can see for itself. By default an integration whose plugin is
 * absent, and packet modules without a backend, are warnings, because each module degrades to a typed failure.
 * An integration the plugin lists as an optional dependency, or names in [optionalIntegrations], is a note instead.
 */
@SculkExperimental
public data class DoctorOptions(
    /** Integration modules, such as `sculk-luckperms`, whose plugin must be installed; a missing one is an error. */
    val requiredIntegrations: Set<String> = emptySet(),
    /** Whether a packet backend must be installed; without one the packet modules report `UnsupportedCapability`. */
    val packetsRequired: Boolean = false,
    /** The Minecraft versions the plugin supports, when narrower than Sculk's. */
    val supportedMinecraft: ClosedRange<MinecraftVersion>? = null,
    /** Whether to run once when the runtime is READY, log a summary and write the JSON dump. */
    val runAtStartup: Boolean = true,
    /**
     * Integration modules the plugin uses only when their plugin is installed, so an absent one is a note, not a
     * warning. An integration whose plugin the metadata lists as an optional dependency counts as one without being
     * named here; [requiredIntegrations] wins over both.
     */
    val optionalIntegrations: Set<String> = emptySet(),
)

/**
 * Reads [RuntimeFacts] from a live server or proxy. Blocking: it reads jars and logs, so the Doctor
 * calls it on [studio.sculk.execution.ExecutionContext.Async] only. Must not throw for a fact it cannot
 * read; it leaves that fact empty instead.
 */
@SculkExperimental
public fun interface FactSource {
    /** The facts of this server or proxy as [options] asks for them. */
    public fun collect(options: DoctorOptions): RuntimeFacts
}
