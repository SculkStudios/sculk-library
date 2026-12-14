package studio.sculk.itest.runtime.first

import com.google.inject.Inject
import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.plugin.annotation.DataDirectory
import com.velocitypowered.api.proxy.ProxyServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import org.slf4j.Logger
import studio.sculk.SculkResult
import studio.sculk.command.command
import studio.sculk.command.velocity.commands
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.passIf
import studio.sculk.itest.harness.scenario
import studio.sculk.velocity.SculkVelocityPlugin
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds

/** Settings with defaults, loaded through the runtime's sculk-config and kotlinx.serialization. */
@Serializable
data class Greeting(val text: String = "hello", val times: Int = 2)

/**
 * The first of two plugins that carry no Kotlin and no Sculk: both come from the `sculk` plugin. Writes
 * `results.properties` and offers [greet] and [finished] to the second plugin, which shuts the proxy down.
 */
class FirstRuntimePlugin @Inject constructor(
    proxy: ProxyServer,
    logger: Logger,
    @DataDirectory dataDirectory: Path,
    container: PluginContainer,
) : SculkVelocityPlugin(proxy, logger, dataDirectory, container) {
    private val results = Scenarios()

    /** Completes once this plugin's scenarios are recorded. */
    val finished = CompletableDeferred<Unit>()

    /** Called by the second plugin with its own lambda: Kotlin function types and SculkResult must be one class on both sides. */
    fun greet(name: String, transform: (String) -> SculkResult<String>): SculkResult<String> = transform("hello $name")

    override suspend fun start() {
        val shared = proxy.pluginManager.getPlugin("sculk").flatMap { it.instance }.map { it.javaClass.classLoader }.orElse(null)
        results.scenario("first-sculk-classes-come-from-the-sculk-plugin") {
            val loader = SculkVelocityPlugin::class.java.classLoader
            passIf(shared != null && loader === shared && javaClass.classLoader !== shared) {
                "SculkVelocityPlugin from $loader, the sculk plugin from $shared, this plugin from ${javaClass.classLoader}"
            }
        }
        results.scenario("first-kotlin-and-kotlinx-come-from-the-sculk-plugin") {
            val loaders = listOf(Unit::class.java, CoroutineScope::class.java, KSerializer::class.java).associate { it.name to it.classLoader }
            passIf(loaders.values.all { it === shared }) { "$loaders, the sculk plugin from $shared" }
        }
        results.scenario("first-settings-load-through-the-shared-serialization") {
            val path = dataDirectory.resolve("settings.yml")
            Files.deleteIfExists(path)
            val file = SculkConfig.load(path, Greeting.serializer()).getOrThrow()
            val settings = file.value
            file.close()
            passIf(settings == Greeting() && Files.readString(path).contains("times: 2")) { "loaded $settings: ${Files.readString(path)}" }
        }
        results.scenario("first-coroutines-run-on-the-plugin-scope") {
            val done = CompletableDeferred<Int>()
            sculk.scope.launch {
                delay(20.milliseconds)
                done.complete(42)
            }
            passIf(done.await() == 42) { "the task never completed" }
        }
        results.scenario("first-command-runs-through-the-shared-commands-module") {
            val ran = CompletableDeferred<String>()
            sculk.commands().register(command("runtime-first") { executes { ran.complete("first") } })
            proxy.commandManager.executeAsync(proxy.consoleCommandSource, "runtime-first").await()
            passIf(ran.await() == "first") { "the command did not run" }
        }
        write()
        finished.complete(Unit)
    }

    override fun stop() {
        results["shutdown-reached"] = "PASS"
        write()
    }

    private fun write() = results.write(dataDirectory.resolve("results.properties"))
}
