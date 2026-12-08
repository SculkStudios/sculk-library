package studio.sculk.entity.adapter

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import org.bukkit.Keyed
import org.bukkit.NamespacedKey
import org.bukkit.entity.Cat
import org.bukkit.entity.Chicken
import org.bukkit.entity.Cow
import org.bukkit.entity.Entity
import org.bukkit.entity.Pig
import org.bukkit.entity.Wolf
import org.bukkit.entity.ZombieNautilus
import studio.sculk.entity.VariantAdapter
import studio.sculk.paper.PaperProbes

/**
 * Pig, cow and chicken variants from Minecraft 1.21.5, zombie nautilus variants from 1.21.11, wolf sound
 * variants from 1.21.5 and the other sound variants from 26.1. Each newer branch runs only behind its
 * probe, so its types are never linked on a server without them. Instantiated by name only.
 */
internal class PaperVariantAdapter : VariantAdapter {
    private val access get() = RegistryAccess.registryAccess()

    private val nautilus = PaperProbes.classExists("org.bukkit.entity.ZombieNautilus\$Variant")
    private val wolfSounds = PaperProbes.classExists("org.bukkit.entity.Wolf\$SoundVariant")
    private val sounds = PaperProbes.classExists("org.bukkit.entity.Cat\$SoundVariant")

    override fun set(entity: Entity, key: NamespacedKey): Boolean? = when {
        entity is Pig -> pick(RegistryKey.PIG_VARIANT, key) { entity.variant = it }
        entity is Cow -> pick(RegistryKey.COW_VARIANT, key) { entity.variant = it }
        entity is Chicken -> pick(RegistryKey.CHICKEN_VARIANT, key) { entity.variant = it }
        nautilus && entity is ZombieNautilus -> pick(RegistryKey.ZOMBIE_NAUTILUS_VARIANT, key) { entity.variant = it }
        else -> null
    }

    override fun setSound(entity: Entity, key: NamespacedKey): Boolean? = when {
        wolfSounds && entity is Wolf -> pick(RegistryKey.WOLF_SOUND_VARIANT, key) { entity.soundVariant = it }
        !sounds -> null
        entity is Cat -> pick(RegistryKey.CAT_SOUND_VARIANT, key) { entity.soundVariant = it }
        entity is Pig -> pick(RegistryKey.PIG_SOUND_VARIANT, key) { entity.soundVariant = it }
        entity is Cow -> pick(RegistryKey.COW_SOUND_VARIANT, key) { entity.soundVariant = it }
        entity is Chicken -> pick(RegistryKey.CHICKEN_SOUND_VARIANT, key) { entity.soundVariant = it }
        else -> null
    }

    /** Hands the entry [key] of [registry] to [apply]; false when the registry has no such entry. */
    private fun <T : Keyed> pick(registry: RegistryKey<T>, key: NamespacedKey, apply: (T) -> Unit): Boolean =
        access.getRegistry(registry).get(key)?.also(apply) != null

    override fun sound(entity: Entity): Key? {
        val variant: Keyed? = when {
            wolfSounds && entity is Wolf -> entity.soundVariant
            !sounds -> null
            entity is Cat -> entity.soundVariant
            entity is Pig -> entity.soundVariant
            entity is Cow -> entity.soundVariant
            entity is Chicken -> entity.soundVariant
            else -> null
        }
        return variant?.key()
    }
}
