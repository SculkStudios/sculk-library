package docs.pages.guides_config_admin

import docs.given.unreachable
import studio.sculk.config.ConfigFile

/** The plugin's loaded configuration, from `SculkConfig.load`. */
val settings: ConfigFile<*> get() = unreachable()
