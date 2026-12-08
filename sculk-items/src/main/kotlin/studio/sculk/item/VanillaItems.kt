@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import io.papermc.paper.registry.RegistryKey
import org.bukkit.Material
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.RegistryNames

/** The names of every vanilla material, read from the running server's `Material` enum, so no registry lookup is needed. */
internal object VanillaItems {
    // Pre-1.13 LEGACY_ constants are not items a configuration can mean.
    val names: RegistryNames by lazy(LazyThreadSafetyMode.PUBLICATION) {
        RegistryNames.of(RegistryKey.ITEM.key(), Material.entries.filterNot { it.name.startsWith("LEGACY_") }.map { it.key })
    }
}
