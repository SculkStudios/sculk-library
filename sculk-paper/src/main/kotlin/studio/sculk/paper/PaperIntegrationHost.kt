package studio.sculk.paper

import org.bukkit.Bukkit
import studio.sculk.annotation.SculkInternal
import studio.sculk.integration.IntegrationHost

/** The Bukkit plugin manager's view of installed plugins, for the integration modules' loader. Any thread. */
@SculkInternal
public object PaperIntegrationHost : IntegrationHost {
    override fun enabled(name: String): Boolean? = Bukkit.getPluginManager().getPlugin(name)?.isEnabled

    override fun version(name: String): String? = Bukkit.getPluginManager().getPlugin(name)?.pluginMeta?.version
}
