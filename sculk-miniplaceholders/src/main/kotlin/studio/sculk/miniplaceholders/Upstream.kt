package studio.sculk.miniplaceholders

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import java.lang.reflect.InvocationTargetException

/**
 * Loads an adapter by name after probing for the upstream API (ADR-0028, ADR-0040), so no class that
 * names an upstream type is linked on a server without the plugin. Names are built from this
 * package, which keeps them right when a consumer relocates Sculk.
 */
internal object Upstream {
    private const val NOT_READY_HINT = "List it under softdepend in plugin.yml so it enables first, and shade this module into the plugin."

    fun <T> load(integration: String, probe: String, adapter: String, trusted: Set<String>): SculkResult<T> {
        val loader = Upstream::class.java.classLoader
        try {
            Class.forName(probe, false, loader)
        } catch (missing: ClassNotFoundException) {
            return SculkFailure.MissingIntegration(integration)
        } catch (missing: LinkageError) {
            return SculkFailure.MissingIntegration(integration)
        }
        val type = Class.forName("${Upstream::class.java.packageName}.$adapter", true, loader)
        return try {
            @Suppress("UNCHECKED_CAST")
            SculkResult.success(type.getDeclaredConstructor(Set::class.java).newInstance(trusted) as T)
        } catch (failure: InvocationTargetException) {
            // The API is on the class path but the plugin has not enabled yet, or failed to.
            if (failure.cause is IllegalStateException) SculkFailure.MissingIntegration(integration, NOT_READY_HINT) else throw failure
        }
    }
}
