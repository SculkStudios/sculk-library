package studio.sculk.doctor.velocity

import com.velocitypowered.api.plugin.PluginContainer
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
import studio.sculk.service.find
import studio.sculk.velocity.VelocityRuntime
import java.nio.file.Path

/**
 * The Doctor for this plugin on Velocity. Unless [DoctorOptions.runAtStartup] is off, it runs once when
 * the proxy starts listening, logs a summary and writes `doctor.json` to [dataDirectory], which defaults
 * to `plugins/<plugin id>`; pass the `@DataDirectory` path when the plugin has one. Register
 * [Doctor.command] with `sculk.commands()` for `/sculk doctor`.
 *
 * Call while the plugin initialises, from any thread.
 */
@SculkExperimental
public fun VelocityRuntime.doctor(
    options: DoctorOptions = DoctorOptions(),
    dataDirectory: Path = Path.of("plugins", container.description.id),
): Doctor = Doctor(this, VelocityFactSource(this), dataDirectory, options).also(Doctor::scheduleStartupRun)

/**
 * Reads the proxy through its plugin manager and the plugins' own jars. Velocity has no library loader
 * and shares classes across plugins, so an unrelocated copy of Sculk or Kotlin in any jar is visible to all.
 */
internal class VelocityFactSource(private val runtime: VelocityRuntime) : FactSource {
    override fun collect(options: DoctorOptions): RuntimeFacts {
        val proxy = runtime.proxy
        val own = runtime.container
        val ownId = own.description.id
        val mainClass = own.instance.map { it.javaClass }.orElse(null)
        val ownContents = RuntimeScan.contents(own.description.source.orElse(null))
        val installed = proxy.pluginManager.plugins.map(::installedPlugin)
        val loaders = listOfNotNull(Doctor::class.java.classLoader, mainClass?.classLoader)
        return RuntimeFacts(
            server = ServerFacts(
                runtime.platform.kind,
                runtime.platform.brand,
                null,
                BUILD.find(proxy.version.version)?.groupValues?.get(1)?.toIntOrNull(),
                proxy.version.version,
                runtime.platform.javaVersion,
            ),
            plugin = PluginFacts(
                name = ownId,
                version = own.description.version.orElse("unknown"),
                classFileJava = mainClass?.let(RuntimeScan::classFileJava) ?: 0,
                apiVersion = null,
                foliaSupported = RuntimeScan.foliaSupported(ownContents.metadata),
                optionalDependencies = own.description.dependencies.filter { it.isOptional }.map { it.id }.toSet(),
            ),
            plugins = installed.map { if (it.name == ownId) withOwnRuntimes(it) else it },
            modules = RuntimeScan.visibleModules(loaders, TestedAnchors.bundled().modules),
            unloadedPlugins = RuntimeScan.unloadedPlugins(Path.of("plugins"), installed.map { it.name }),
            options = options,
            commands = runtime.services.find<CommandRegistry>()?.commands.orEmpty(),
        )
    }

    private fun installedPlugin(container: PluginContainer): InstalledPlugin {
        val description = container.description
        val (sculk, kotlin) = RuntimeScan.exposedRuntimes(RuntimeScan.contents(description.source.orElse(null)), emptyList())
        return InstalledPlugin(description.id, description.version.orElse("unknown"), container.instance.isPresent, sculk, kotlin)
    }

    private fun withOwnRuntimes(plugin: InstalledPlugin): InstalledPlugin = plugin.copy(
        sculkVersion = if (OwnRuntimes.sculkUnrelocated) TestedAnchors.bundled().sculkVersion else null,
        kotlinVersion = if (OwnRuntimes.kotlinUnrelocated) KotlinVersion.CURRENT.toString() else null,
    )

    private companion object {
        val BUILD = Regex("""-b(\d+)\)?$""")
    }
}
