package docs.pages.guides_config_admin

import docs.given.unreachable
import kotlinx.serialization.Serializable
import studio.sculk.config.ConfigFile
import studio.sculk.config.admin.ConfigAdminMenuConfig

/** The plugin's loaded configuration, from `SculkConfig.load`. */
val settings: ConfigFile<*> get() = unreachable()

/** A plugin configuration that carries the editor's look, as the guide's restyling example declares it. */
@Serializable
data class PluginSettings(val editor: ConfigAdminMenuConfig = ConfigAdminMenuConfig())

val pluginSettings: ConfigFile<PluginSettings> get() = unreachable()
