package docs.pages.guides_registry

import docs.given.unreachable
import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.bootstrap.PluginBootstrap
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.block.BlockType
import org.bukkit.entity.Cat
import org.bukkit.entity.Cow
import org.bukkit.inventory.EquipmentSlotGroup
import studio.sculk.*
import studio.sculk.entity.setSoundVariant
import studio.sculk.entity.setVariant
import studio.sculk.registry.*

/** The `BootstrapContext` Paper hands `PluginBootstrap.bootstrap`, for fragments that run there. */
internal val context: BootstrapContext get() = unreachable()
internal val cat: Cat get() = unreachable()
internal val cow: Cow get() = unreachable()

/** The plugin's own settings: `breakable` is a list of block ids and `#tags` from its config. */
internal class RegistrySettings(val breakable: List<String>)

internal val settings: RegistrySettings get() = unreachable()
