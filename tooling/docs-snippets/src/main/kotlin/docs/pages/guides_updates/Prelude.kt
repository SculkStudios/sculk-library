package docs.pages.guides_updates

import docs.given.unreachable
import kotlinx.serialization.Serializable
import org.bukkit.plugin.java.JavaPlugin
import studio.sculk.testkit.FakeRuntime
import studio.sculk.update.UpdateSettings
import studio.sculk.update.Updates
import studio.sculk.update.testing.FakeUpdateChecker
import kotlin.time.Duration

@Serializable
internal data class Settings(val updates: UpdateSettings = UpdateSettings())

internal val settings: Settings get() = unreachable()

// The Gradle plugin generates SculkMetrics in the plugin's own package; this stands in for it.
internal object SculkMetrics {
    fun start(plugin: JavaPlugin): Metrics = unreachable()
}

internal class Metrics {
    fun shutdown() {}
}
