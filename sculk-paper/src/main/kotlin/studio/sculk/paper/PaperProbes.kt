package studio.sculk.paper

import studio.sculk.annotation.SculkInternal
import studio.sculk.capability.CapabilityKey
import kotlin.reflect.KClass

/**
 * The one way Sculk's Paper modules probe the server's API and load an adapter compiled against a newer
 * anchor: probe first, then load by name, so an adapter is never linked on a server without what it
 * uses. Folia and Canvas fork Paper at their own commit, so the API is probed, never the version. Not API.
 */
@SculkInternal
public object PaperProbes {
    /** Whether the server has the [PaperCapabilities] feature [key], probed once; usable before any runtime, as at bootstrap. */
    public fun has(key: CapabilityKey<Unit>): Boolean = PaperCapabilities.isPresent(key)

    /** Whether [name] can be loaded through [loader], without initialising it. */
    public fun classExists(name: String, loader: ClassLoader? = PaperProbes::class.java.classLoader): Boolean = try {
        Class.forName(name, false, loader)
        true
    } catch (_: ClassNotFoundException) {
        false
    } catch (_: LinkageError) {
        false
    }

    /** Whether [type] has the public method [name] taking exactly [parameters]. */
    public fun methodExists(type: Class<*>, name: String, vararg parameters: Class<*>): Boolean = try {
        type.getMethod(name, *parameters)
        true
    } catch (_: NoSuchMethodException) {
        false
    }

    /** Whether [type] has the public field [name]. */
    public fun fieldExists(type: Class<*>, name: String): Boolean = try {
        type.getField(name)
        true
    } catch (_: NoSuchFieldException) {
        false
    }

    /** A new [implementation], loaded through [type]'s class loader with its no-argument constructor, as [type]. */
    public fun <T : Any> load(type: KClass<T>, implementation: String): T =
        type.java.cast(Class.forName(implementation, true, type.java.classLoader).getDeclaredConstructor().newInstance())

    /** [load], when [present]; null otherwise, and the implementation is never linked. */
    public fun <T : Any> loadIf(present: Boolean, type: KClass<T>, implementation: String): T? =
        if (present) load(type, implementation) else null
}
