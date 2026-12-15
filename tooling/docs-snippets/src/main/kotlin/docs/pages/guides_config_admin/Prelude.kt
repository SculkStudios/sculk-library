package docs.pages.guides_config_admin

import docs.given.unreachable
import kotlinx.serialization.Serializable
import org.bukkit.inventory.ItemStack
import studio.sculk.config.ConfigFile
import studio.sculk.config.admin.ConfigAdminMenuConfig
import studio.sculk.item.ItemSpec

/** The plugin's loaded configuration, from `SculkConfig.load`. */
val settings: ConfigFile<*> get() = unreachable()

/** A plugin configuration that carries the editor's look, as the guide's restyling example declares it. */
@Serializable
data class PluginSettings(val editor: ConfigAdminMenuConfig = ConfigAdminMenuConfig())

val pluginSettings: ConfigFile<PluginSettings> get() = unreachable()

/** One action of a vote reward, an entry of a list in the plugin's rewards file. */
@Serializable
data class RewardAction(val type: String = "command", val value: String = "")

/** An item as the plugin's configuration writes it, which the plugin can read from a stack. */
@Serializable
data class MenuItem(val material: String = "paper", val amount: Int = 1) {
    companion object {
        fun of(stack: ItemStack): MenuItem = MenuItem(stack.type.key.key, stack.amount)
    }
}

/** The plugin's own icon for a reward action. */
fun iconOf(action: RewardAction): ItemSpec = unreachable()

/** The plugin's rewards file, whose lists the editor edits. */
val rewards: ConfigFile<*> get() = unreachable()
