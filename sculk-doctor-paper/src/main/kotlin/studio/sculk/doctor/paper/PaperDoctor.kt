package studio.sculk.doctor.paper

import io.papermc.paper.ServerBuildInfo
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginDescriptionFile
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandRegistry
import studio.sculk.doctor.Doctor
import studio.sculk.doctor.DoctorOptions
import studio.sculk.doctor.FactSource
import studio.sculk.doctor.InstalledPlugin
import studio.sculk.doctor.OwnRuntimes
import studio.sculk.doctor.PluginFacts
import studio.sculk.doctor.RuntimeFacts
import studio.sculk.doctor.RuntimeScan
import studio.sculk.doctor.ServerFacts
import studio.sculk.doctor.TestedAnchors
import studio.sculk.paper.PaperRuntime
import studio.sculk.service.find
import java.nio.file.Path

/**
 * The Doctor for this plugin on Paper, Folia or Canvas. Unless [DoctorOptions.runAtStartup] is off, it
 * runs once on the first tick after every plugin has enabled, logs a summary and writes `doctor.json` to
 * the data folder. Register [Doctor.command] with `sculk.commands()` for `/sculk doctor`.
 *
 * Call while the plugin enables, from any thread.
 */
@SculkExperimental
public fun PaperRuntime.doctor(options: DoctorOptions = DoctorOptions()): Doctor =
    Doctor(this, PaperFactSource(this), plugin.dataFolder.toPath(), options).also(Doctor::scheduleStartupRun)

/**
 * Reads the server through the Bukkit plugin manager, the plugins' own jars and `logs/latest.log`.
 * The plugin list is a snapshot that Paper hands out from any thread.
 */
internal class PaperFactSource(private val runtime: PaperRuntime) : FactSource {
    override fun collect(options: DoctorOptions): RuntimeFacts {
        val plugin = runtime.plugin
        val server = plugin.server
        val platform = runtime.platform
        val build = ServerBuildInfo.buildInfo().buildNumber().let { if (it.isPresent) it.asInt else null }
        val ownContents = RuntimeScan.contents(RuntimeScan.jarOf(plugin.javaClass))
        val installed = server.pluginManager.plugins.map { other -> installedPlugin(other) }
        val own = PluginFacts(
            name = plugin.name,
            version = plugin.pluginMeta.version,
            classFileJava = RuntimeScan.classFileJava(plugin.javaClass),
            apiVersion = plugin.pluginMeta.apiVersion,
            foliaSupported = RuntimeScan.foliaSupported(ownContents.metadata),
            optionalDependencies = plugin.pluginMeta.pluginSoftDependencies.toSet(),
        )
        val loaders = listOf(Doctor::class.java.classLoader, plugin.javaClass.classLoader)
        return RuntimeFacts(
            server = ServerFacts(platform.kind, platform.brand, platform.minecraft, build, null, platform.javaVersion),
            plugin = own,
            plugins = installed.map { if (it.name == plugin.name) withOwnRuntimes(it) else it },
            modules = RuntimeScan.visibleModules(loaders, TestedAnchors.bundled().modules),
            unloadedPlugins = RuntimeScan.unloadedPlugins(server.pluginsFolder.toPath(), installed.map { it.name }),
            loggedWarnings = RuntimeScan.loggedWarnings(Path.of("logs", "latest.log"), plugin.name),
            options = options,
            commands = runtime.services.find<CommandRegistry>()?.commands.orEmpty(),
        )
    }

    private fun installedPlugin(plugin: Plugin): InstalledPlugin {
        val meta = plugin.pluginMeta
        // Bukkit-style plugins list libraries in their metadata; a Paper plugin's loader is code, so it shows none.
        val libraries = (meta as? PluginDescriptionFile)?.libraries.orEmpty()
        val (sculk, kotlin) = RuntimeScan.exposedRuntimes(RuntimeScan.contents(RuntimeScan.jarOf(plugin.javaClass)), libraries)
        return InstalledPlugin(meta.name, meta.version, plugin.isEnabled, sculk, kotlin)
    }

    /** This plugin's own copies are known exactly, wherever they were loaded from. */
    private fun withOwnRuntimes(plugin: InstalledPlugin): InstalledPlugin = plugin.copy(
        sculkVersion = if (OwnRuntimes.sculkUnrelocated) TestedAnchors.bundled().sculkVersion else null,
        kotlinVersion = if (OwnRuntimes.kotlinUnrelocated) KotlinVersion.CURRENT.toString() else null,
    )
}
