package studio.sculk.itest.leaks

import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin

/**
 * Removes a disabled plugin from Paper's plugin manager, which is what `/reload` does to every
 * plugin with `clearPlugins` and what Paper offers no API for. Disabling alone leaves the plugin in
 * the manager's list and name map, so its class loader could never be collected; everything else
 * still holding the plugin after this is what the suite is looking for.
 */
internal object PaperUnload {
    /** What was removed, for the report. Reflection on Paper internals: each step that fails says so. */
    fun forget(plugin: Plugin): List<String> {
        val done = ArrayList<String>()
        val loader = Bukkit.getServer().javaClass.classLoader
        val impl = runCatching {
            Class.forName("io.papermc.paper.plugin.manager.PaperPluginManagerImpl", true, loader).getMethod("getInstance").invoke(null)
        }.getOrElse { return listOf("no PaperPluginManagerImpl: $it") }
        val instances = field(impl, "instanceManager") ?: return listOf("no instanceManager")
        (field(instances, "plugins") as? MutableList<*>)?.let { if (it.remove(plugin)) done += "plugins" }
        (field(instances, "lookupNames") as? MutableMap<*, *>)?.let { names ->
            if (names.values.removeIf { it === plugin }) done += "lookupNames"
        }
        field(instances, "dependencyTree")?.let { tree ->
            val remove = tree.javaClass.methods.firstOrNull { it.name == "remove" && it.parameterCount == 1 }
            if (remove != null && runCatching { remove.invoke(tree, plugin.pluginMeta) }.isSuccess) done += "dependencyTree"
        }
        return done
    }

    private fun field(owner: Any, name: String): Any? {
        var type: Class<*>? = owner.javaClass
        while (type != null) {
            type.declaredFields.firstOrNull { it.name == name }?.let { field ->
                field.isAccessible = true
                return field.get(owner)
            }
            type = type.superclass
        }
        return null
    }
}
