package studio.sculk.velocity.runtime

import com.google.inject.Inject
import com.velocitypowered.api.event.PostOrder
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.proxy.ProxyServer
import org.slf4j.Logger
import studio.sculk.annotation.SculkInternal

/**
 * The `sculk` Velocity plugin. It runs no Sculk runtime of its own: its jar carries Kotlin, kotlinx and the Sculk
 * modules once, unrelocated, and Velocity's plugin class loaders resolve every dependent plugin's references to
 * them. At proxy start it names its dependents and reports any built against a Sculk it cannot serve.
 */
@SculkInternal
public class SculkRuntimePlugin @Inject constructor(
    private val proxy: ProxyServer,
    private val logger: Logger,
    private val container: PluginContainer,
) {
    // Velocity finds a handler by its event parameter, which the body does not need.
    @Subscribe(order = PostOrder.FIRST)
    private fun onProxyInitialize(@Suppress("UNUSED_PARAMETER") event: ProxyInitializeEvent) {
        val version = container.description.version.orElse("unknown")
        val dependents = proxy.pluginManager.plugins.filter { plugin ->
            plugin.description.dependencies.any { it.id == container.description.id }
        }
        val names = dependents.map { it.description.id }.sorted()
        logger.info("Sculk $version on Kotlin ${KotlinVersion.CURRENT}, shared by ${names.size} plugins: ${names.joinToString()}")
        dependents.forEach { plugin ->
            val required = plugin.description.source.map(RuntimeRequirement::read).orElse(null) ?: return@forEach
            RuntimeRequirement.problem(plugin.description.id, required, version)?.let(logger::error)
        }
    }
}
