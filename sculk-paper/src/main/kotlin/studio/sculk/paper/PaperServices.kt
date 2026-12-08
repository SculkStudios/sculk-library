package studio.sculk.paper

import studio.sculk.annotation.SculkInternal
import kotlin.reflect.KClass

/**
 * The one [type] service of this runtime, made by [create] on first use and the same instance on every
 * later call; it lives as long as the runtime and closes with it. How every platform-bound entry point,
 * such as `Menus(runtime)` or `Worlds(runtime)`, caches itself. Not API.
 */
@SculkInternal
public fun <T : Any> PaperRuntime.service(type: KClass<T>, create: () -> T): T =
    synchronized(services) { services.find(type) ?: services.register(type, create()) }

/**
 * Checks an option given to a cached entry point against the one its service was created with: null
 * means "whatever it has", anything else must equal it. Throws [IllegalStateException]
 * naming [service] and [option] otherwise, as a second, different configuration would be ignored.
 */
@SculkInternal
public fun requireSameOption(service: String, option: String, given: Any?, current: Any?) {
    check(given == null || given == current) {
        "$service for this plugin already exists with another $option; pass the same $option on every call, or none."
    }
}
