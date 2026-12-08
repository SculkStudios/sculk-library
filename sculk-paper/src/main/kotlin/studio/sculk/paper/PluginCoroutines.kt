package studio.sculk.paper

import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import org.bukkit.plugin.Plugin
import studio.sculk.runtime.SculkLog

/**
 * The kotlinx.coroutines copy a plugin brings, shaded into its jar or loaded through its `libraries`,
 * starts the `Dispatchers.Default` and `Dispatchers.IO` worker threads, and their core threads never
 * end on their own. Each worker's class belongs to that copy, so after a disable they would keep the
 * plugin's class loader reachable for the life of the server. A copy the server or another plugin
 * provides is shared and is never shut down.
 */
internal object PluginCoroutines {
    /** Runs when the runtime closes, after its scope has cancelled every coroutine it started. */
    @OptIn(DelicateCoroutinesApi::class)
    fun release(plugin: Plugin, log: SculkLog) {
        if (!releases(plugin.isEnabled, Dispatchers::class.java.classLoader, plugin.javaClass.classLoader)) return
        forgetThreadEventLoop()
        // The shutdown joins every worker; a worker stuck in blocking code must not hang the disabling thread.
        val stopping = Thread({ Dispatchers.shutdown() }, "sculk-${plugin.name}-coroutines-shutdown").apply {
            isDaemon = true
            start()
        }
        stopping.join(SHUTDOWN_WAIT_MILLIS)
        if (stopping.isAlive) {
            log.warn(
                "${plugin.name}'s coroutine threads did not stop within $SHUTDOWN_WAIT_MILLIS ms; its classes stay loaded until they do.",
            )
        }
    }

    /**
     * Removes the event loop kotlinx keeps in a thread local of the calling thread once a coroutine has resumed
     * there without a dispatch. It never removes itself, and its class would hold the plugin's loader from the
     * thread; a loop still running is left alone. Other threads' loops are out of reach (COMPATIBILITY.md).
     */
    fun forgetThreadEventLoop() {
        runCatching {
            val holder = Class.forName(
                "${Dispatchers::class.java.packageName}.ThreadLocalEventLoop",
                true,
                Dispatchers::class.java.classLoader,
            )
            val ref = holder.getDeclaredField("ref").apply { isAccessible = true }.get(null) as ThreadLocal<*>
            val loop = ref.get() ?: return
            if (loop.javaClass.getMethod("isActive").invoke(loop) == false) ref.remove()
        }
    }

    /**
     * Whether closing a runtime shuts the plugin's copy down. Only while the plugin disables: a shutdown cannot be
     * undone, and a plugin that closes one runtime and keeps running (a second runtime, a reload) still needs its dispatchers.
     */
    fun releases(pluginEnabled: Boolean, library: ClassLoader?, plugin: ClassLoader?): Boolean = !pluginEnabled && isOwn(library, plugin)

    /** Whether [library] is [plugin]'s own loader or the library loader Paper made for that plugin alone. */
    fun isOwn(library: ClassLoader?, plugin: ClassLoader?): Boolean =
        library != null && plugin != null && (library === plugin || library === libraryLoaderOf(plugin))

    // Paper keeps a plugin's library loader in a private `libraryLoader` field of both of its plugin loaders and
    // offers no API for it. Unreadable means unknown, and an unknown copy is treated as shared.
    private fun libraryLoaderOf(plugin: ClassLoader): ClassLoader? = generateSequence<Class<*>>(plugin.javaClass) { it.superclass }
        .mapNotNull { type ->
            type.declaredFields.firstOrNull {
                it.name == "libraryLoader" &&
                    ClassLoader::class.java.isAssignableFrom(it.type)
            }
        }
        .firstOrNull()
        ?.let { field ->
            runCatching {
                field.isAccessible = true
                field.get(plugin) as? ClassLoader
            }.getOrNull()
        }

    private const val SHUTDOWN_WAIT_MILLIS = 5_000L
}
