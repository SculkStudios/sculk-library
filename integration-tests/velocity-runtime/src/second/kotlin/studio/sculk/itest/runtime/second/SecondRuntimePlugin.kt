package studio.sculk.itest.runtime.second

import com.google.inject.Inject
import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.plugin.annotation.DataDirectory
import com.velocitypowered.api.proxy.ProxyServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout
import org.slf4j.Logger
import studio.sculk.SculkResult
import studio.sculk.command.command
import studio.sculk.command.velocity.commands
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.passIf
import studio.sculk.itest.harness.scenario
import studio.sculk.itest.runtime.first.FirstRuntimePlugin
import studio.sculk.velocity.SculkVelocityPlugin
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * The second plugin on the shared runtime. It calls into the first plugin with Kotlin and Sculk types, runs its own
 * command beside the first one's, writes `results.properties` and shuts the proxy down.
 */
class SecondRuntimePlugin @Inject constructor(
    proxy: ProxyServer,
    logger: Logger,
    @DataDirectory dataDirectory: Path,
    container: PluginContainer,
) : SculkVelocityPlugin(proxy, logger, dataDirectory, container) {
    private val results = Scenarios()

    override suspend fun start() {
        val shared = proxy.pluginManager.getPlugin("sculk").flatMap { it.instance }.map { it.javaClass.classLoader }.orElse(null)
        val first = proxy.pluginManager.getPlugin("sculk-runtime-first").flatMap { it.instance }.orElse(null) as? FirstRuntimePlugin
        results.scenario("second-sculk-classes-come-from-the-sculk-plugin") {
            val loaders = listOf(SculkVelocityPlugin::class.java, SculkResult::class.java, Unit::class.java).map { it.classLoader }
            passIf(shared != null && loaders.all { it === shared } && javaClass.classLoader !== shared) {
                "$loaders, the sculk plugin from $shared, this plugin from ${javaClass.classLoader}"
            }
        }
        results.scenario("second-a-kotlin-lambda-and-a-result-cross-between-plugins") {
            if (first == null) return@scenario "FAIL: sculk-runtime-first is not loaded, or its instance is another class"
            val greeting = first.greet("second") { text -> SculkResult.success("$text!") }
            passIf(greeting == SculkResult.success("hello second!")) { "got $greeting" }
        }
        results.scenario("second-each-plugin-keeps-its-own-runtime-and-scope") {
            if (first == null) return@scenario "FAIL: sculk-runtime-first is not loaded"
            withTimeout(30.seconds) { first.finished.await() }
            passIf(first.sculk !== sculk && first.sculk.scope !== sculk.scope) { "the two plugins share one runtime" }
        }
        results.scenario("second-command-runs-beside-the-first-plugins-command") {
            val ran = CompletableDeferred<String>()
            sculk.commands().register(command("runtime-second") { executes { ran.complete("second") } })
            val console = proxy.consoleCommandSource
            proxy.commandManager.executeAsync(console, "runtime-second").await()
            val both = proxy.commandManager.hasCommand("runtime-first") && proxy.commandManager.hasCommand("runtime-second")
            passIf(ran.await() == "second" && both) { "ran ${ran.isCompleted}, both registered $both" }
        }
        write()
        proxy.shutdown()
    }

    override fun stop() {
        results["shutdown-reached"] = "PASS"
        write()
    }

    private fun write() = results.write(dataDirectory.resolve("results.properties"))
}
