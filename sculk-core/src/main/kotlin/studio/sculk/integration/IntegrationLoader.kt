package studio.sculk.integration

import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import java.lang.reflect.InvocationTargetException

/**
 * What a platform knows about installed plugins, for [IntegrationLoader]. A neutral integration that
 * cannot reach the platform passes none, and the loader then relies on the adapter's own checks.
 */
@SculkInternal
public interface IntegrationHost {
    /** Whether the plugin registered as [name] is enabled, or null when it is not installed. */
    public fun enabled(name: String): Boolean?

    /** The version the plugin registered as [name] declares, or null when it is not installed. */
    public fun version(name: String): String?
}

/**
 * Loads an integration's adapter by name after probing for the upstream API (ADR-0028, ADR-0040), so
 * no class that names an upstream type links on a server without the plugin. Every integration module
 * goes through here, so each one keeps the promise of returning a failure rather than throwing.
 *
 * The adapter is named relative to `anchor`'s package and loaded by its class loader, which keeps
 * the name right when a consumer relocates Sculk.
 */
@SculkInternal
public object IntegrationLoader {
    /** Why an installed integration is not usable yet: the plugin enables after the caller. */
    public const val NOT_READY_HINT: String =
        "List it under softdepend in plugin.yml so it enables first, and shade the Sculk integration module into the plugin."

    /**
     * The adapter `anchor.package.adapter`, constructed with [arguments] (parameter type to value), as [type].
     *
     * Fails with [SculkFailure.MissingIntegration] when [probe] is absent or none of [plugins] is
     * enabled on [host]; with [SculkFailure.IncompatibleIntegration] when the upstream classes are
     * present but do not link against the adapter (a renamed class, a removed method, a failing static
     * initialiser), carrying the installed version; and with [SculkFailure.OperationFailed] when the
     * adapter class itself is missing from the jar, which a minimised shadow jar causes.
     *
     * [plugins] are the names the upstream plugin registers under; the first one installed is the one
     * reported. Throws only for a programmer error in the adapter: no matching constructor.
     *
     * The adapter is returned behind a guard, as [type] must be an interface: an upstream that stops
     * linking later, while the server runs, disables the adapter and is reported once to [onBroken]
     * (the server log when null). From then on a method returning [SculkResult] returns
     * [SculkFailure.IncompatibleIntegration] and any other method throws it as [studio.sculk.SculkFailureException].
     */
    public fun <T : Any> load(
        integration: String,
        probe: String,
        anchor: Class<*>,
        adapter: String,
        type: Class<T>,
        plugins: List<String> = listOf(integration),
        host: IntegrationHost? = null,
        arguments: List<Pair<Class<*>, Any?>> = emptyList(),
        onBroken: FailureReporter? = null,
    ): SculkResult<T> {
        val loader = anchor.classLoader
        val version = { installedVersion(plugins, host) ?: packageVersion(probe, loader) }
        try {
            Class.forName(probe, false, loader)
        } catch (missing: ClassNotFoundException) {
            return SculkFailure.MissingIntegration(integration)
        } catch (broken: LinkageError) {
            return SculkFailure.IncompatibleIntegration(integration, version(), broken)
        }
        if (host != null && plugins.none { host.enabled(it) == true }) return SculkFailure.MissingIntegration(integration, NOT_READY_HINT)
        val name = "${anchor.packageName}.$adapter"
        val instance = try {
            val adapterType = Class.forName(name, true, loader)
            val constructor = adapterType.getDeclaredConstructor(*arguments.map { it.first }.toTypedArray())
            constructor.newInstance(*arguments.map { it.second }.toTypedArray())
        } catch (missing: ClassNotFoundException) {
            return SculkFailure.OperationFailed(
                "load the $integration integration",
                missing,
                "$name is missing from the plugin jar; exclude the Sculk integration module from the shadow jar's minimize().",
            )
        } catch (broken: LinkageError) {
            return SculkFailure.IncompatibleIntegration(integration, version(), broken)
        } catch (thrown: InvocationTargetException) {
            val cause = thrown.cause ?: thrown
            // Upstream APIs throw IllegalStateException from their provider until the plugin has enabled.
            if (cause is IllegalStateException) return SculkFailure.MissingIntegration(integration, NOT_READY_HINT)
            return SculkFailure.IncompatibleIntegration(integration, version(), cause)
        }
        val reporter = onBroken ?: FailureReporter { failure -> LOG.log(System.Logger.Level.WARNING, failure.describe()) }
        val guard = IntegrationGuard(integration, version, reporter, type.packageName)
        return SculkResult.success(guard.wrap(type, type.cast(instance)))
    }

    /** Whether [className] can be found by [anchor]'s class loader, without initialising it. */
    public fun present(className: String, anchor: Class<*>): Boolean = try {
        Class.forName(className, false, anchor.classLoader)
        true
    } catch (missing: ClassNotFoundException) {
        false
    } catch (broken: LinkageError) {
        false
    }

    private val LOG: System.Logger = System.getLogger("studio.sculk.integration")

    private fun installedVersion(plugins: List<String>, host: IntegrationHost?): String? =
        host?.let { plugins.firstNotNullOfOrNull(it::version) }

    private fun packageVersion(probe: String, loader: ClassLoader?): String? = try {
        Class.forName(probe, false, loader).`package`?.implementationVersion
    } catch (missing: ClassNotFoundException) {
        null
    } catch (broken: LinkageError) {
        null
    }
}
