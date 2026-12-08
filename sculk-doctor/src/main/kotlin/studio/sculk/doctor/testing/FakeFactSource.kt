package studio.sculk.doctor.testing

import studio.sculk.annotation.SculkExperimental
import studio.sculk.doctor.DoctorOptions
import studio.sculk.doctor.FactSource
import studio.sculk.doctor.InstalledPlugin
import studio.sculk.doctor.ModuleCopy
import studio.sculk.doctor.PluginFacts
import studio.sculk.doctor.RuntimeFacts
import studio.sculk.doctor.ServerFacts
import studio.sculk.runtime.PlatformInfo
import studio.sculk.version.MinecraftVersion

/**
 * A [FactSource] for tests: returns [facts] with the options the Doctor passes, and counts collections.
 * Change [facts] between runs to model a server that changes. Thread-safe.
 */
@SculkExperimental
public class FakeFactSource(facts: RuntimeFacts = healthyPaper()) : FactSource {
    @Volatile
    public var facts: RuntimeFacts = facts

    @Volatile
    public var collections: Int = 0
        private set

    override fun collect(options: DoctorOptions): RuntimeFacts {
        synchronized(this) { collections++ }
        return facts.copy(options = options)
    }

    @SculkExperimental
    public companion object {
        /** A Paper 26.3 server at Sculk's pinned build on Java 25, with one plugin on one Sculk release: every check passes. */
        public fun healthyPaper(sculkVersion: String = "6.0.0", plugin: String = "TestPlugin"): RuntimeFacts = RuntimeFacts(
            server = ServerFacts(PlatformInfo.Kind.PAPER, "Paper 26.3 build 273", MinecraftVersion.of(26, 3), 273, null, 25),
            plugin = PluginFacts(plugin, "1.0.0", classFileJava = 21, apiVersion = "1.21.4", foliaSupported = true),
            plugins = listOf(InstalledPlugin(plugin, "1.0.0", enabled = true, sculkVersion = sculkVersion)),
            modules = listOf("sculk-core", "sculk-paper", "sculk-doctor").map { ModuleCopy(it, sculkVersion) },
        )

        /** A Velocity 4.3.1 proxy on Java 25 with one plugin: every check passes. */
        public fun healthyVelocity(sculkVersion: String = "6.0.0", plugin: String = "testplugin"): RuntimeFacts = RuntimeFacts(
            server = ServerFacts(PlatformInfo.Kind.VELOCITY, "Velocity 4.3.1", null, 45, "4.3.1", 25),
            plugin = PluginFacts(plugin, "1.0.0", classFileJava = 21, apiVersion = null, foliaSupported = false),
            plugins = listOf(InstalledPlugin(plugin, "1.0.0", enabled = true)),
            modules = listOf("sculk-core", "sculk-velocity", "sculk-doctor").map { ModuleCopy(it, sculkVersion) },
        )
    }
}
