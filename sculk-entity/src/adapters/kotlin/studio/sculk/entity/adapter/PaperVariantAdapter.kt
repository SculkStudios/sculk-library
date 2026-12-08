package studio.sculk.entity.adapter

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import org.bukkit.NamespacedKey
import org.bukkit.entity.Chicken
import org.bukkit.entity.Cow
import org.bukkit.entity.Entity
import org.bukkit.entity.Pig
import studio.sculk.entity.VariantAdapter

/** Pig, cow and chicken variants through their registries, from Minecraft 1.21.5. Instantiated by name only. */
internal class PaperVariantAdapter : VariantAdapter {
    private val access get() = RegistryAccess.registryAccess()

    override fun set(entity: Entity, key: NamespacedKey): Boolean? = when (entity) {
        is Pig -> access.getRegistry(RegistryKey.PIG_VARIANT).get(key)?.let { entity.variant = it } != null
        is Cow -> access.getRegistry(RegistryKey.COW_VARIANT).get(key)?.let { entity.variant = it } != null
        is Chicken -> access.getRegistry(RegistryKey.CHICKEN_VARIANT).get(key)?.let { entity.variant = it } != null
        else -> null
    }
}
