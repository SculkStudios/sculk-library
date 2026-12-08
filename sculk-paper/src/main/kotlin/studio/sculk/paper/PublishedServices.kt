@file:OptIn(SculkExperimental::class)

package studio.sculk.paper

import org.bukkit.Bukkit
import org.bukkit.plugin.ServicePriority
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import kotlin.reflect.KClass

/**
 * Publishes [service] as this plugin's [type] through Bukkit's `ServicesManager`, where other plugins
 * find it, until [scope] closes or the returned handle does; then it is unregistered. For a plugin
 * whose API others build on, an economy, punishments or votes:
 *
 * ```kotlin
 * sculk.publishService<VotesApi>(VotesService(database))
 * ```
 *
 * [type] must come from a jar both plugins load unrelocated, usually this plugin's own API package:
 * a type relocated into each plugin is a different class to each. Unlike `runtime.services`, which no
 * other plugin can see, this is shared on purpose. Call it while the plugin enables, on the global
 * region, as Bukkit fires its service events there.
 */
@SculkExperimental
public fun <T : Any> PaperRuntime.publishService(
    type: KClass<T>,
    service: T,
    priority: ServicePriority = ServicePriority.Normal,
    scope: SculkScope = this.scope,
): SculkHandle {
    val services = Bukkit.getServicesManager()
    services.register(type.java, service, plugin, priority)
    return scope.resources.ownedHandle { services.unregister(type.java, service) }
}

/** [publishService] for a reified [T]. */
@SculkExperimental
public inline fun <reified T : Any> PaperRuntime.publishService(
    service: T,
    priority: ServicePriority = ServicePriority.Normal,
    scope: SculkScope = this.scope,
): SculkHandle = publishService(T::class, service, priority, scope)

/**
 * The [type] another plugin published with the highest priority, or null when none has. Read it when
 * you use it rather than once at startup: the publishing plugin may disable and enable again.
 */
@SculkExperimental
public fun <T : Any> PaperRuntime.findService(type: KClass<T>): T? = Bukkit.getServicesManager().load(type.java)

/** The service published as [T], found as [findService] finds it, or null when no plugin published one. */
@SculkExperimental
public inline fun <reified T : Any> PaperRuntime.findService(): T? = findService(T::class)
