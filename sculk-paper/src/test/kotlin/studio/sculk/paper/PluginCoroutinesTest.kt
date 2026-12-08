package studio.sculk.paper

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluginCoroutinesTest {
    // Shaped like Paper's plugin loaders, which keep the plugin's library loader in a private field of this name.
    private class PluginLoader(@Suppress("unused") private val libraryLoader: ClassLoader?) : ClassLoader(null)

    private class Loader : ClassLoader(null)

    @Test
    fun `a copy shaded into the plugin is the plugin's own`() {
        val plugin = PluginLoader(null)
        assertTrue(PluginCoroutines.isOwn(plugin, plugin))
    }

    @Test
    fun `a copy in the library loader Paper made for the plugin is the plugin's own`() {
        val libraries = Loader()
        assertTrue(PluginCoroutines.isOwn(libraries, PluginLoader(libraries)))
    }

    @Test
    fun `a copy from the server or another plugin is shared and never shut down`() {
        val plugin = PluginLoader(Loader())
        assertFalse(PluginCoroutines.isOwn(Loader(), plugin))
        assertFalse(PluginCoroutines.isOwn(PluginLoader(null), plugin))
        assertFalse(PluginCoroutines.isOwn(javaClass.classLoader, plugin))
    }

    @Test
    fun `a copy on the boot loader or a loader of unknown shape is treated as shared`() {
        assertFalse(PluginCoroutines.isOwn(null, PluginLoader(null)))
        assertFalse(PluginCoroutines.isOwn(Loader(), Loader()))
    }

    @Test
    fun `an own copy is shut down only while the plugin disables`() {
        val plugin = PluginLoader(null)
        assertTrue(PluginCoroutines.releases(pluginEnabled = false, plugin, plugin))
        assertFalse(PluginCoroutines.releases(pluginEnabled = true, plugin, plugin))
    }

    @Test
    fun `a shared copy is never shut down, even while the plugin disables`() {
        assertFalse(PluginCoroutines.releases(pluginEnabled = false, Loader(), PluginLoader(Loader())))
    }

    @Test
    fun `the event loop an undispatched resumption leaves on the closing thread is removed`() {
        val seen = ArrayList<Boolean>()
        val thread = Thread {
            CoroutineScope(Dispatchers.Unconfined).launch { }
            seen += threadEventLoop() != null
            PluginCoroutines.forgetThreadEventLoop()
            seen += threadEventLoop() != null
        }
        thread.start()
        thread.join()
        assertEquals(listOf(true, false), seen)
    }

    private fun threadEventLoop(): Any? {
        val holder = Class.forName("kotlinx.coroutines.ThreadLocalEventLoop")
        return (holder.getDeclaredField("ref").apply { isAccessible = true }.get(null) as ThreadLocal<*>).get()
    }
}
