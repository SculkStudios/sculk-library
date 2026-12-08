package studio.sculk.craftengine

import net.kyori.adventure.key.Key
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import studio.sculk.item.CustomItemSource
import studio.sculk.paper.PaperIntegrationHost
import studio.sculk.paper.PaperRuntime

/**
 * CraftEngine's items, blocks and furniture as a [CustomItemSource] (ADR-0040), when CraftEngine is
 * installed and enabled; otherwise a `SculkFailure.MissingIntegration`. Ids are CraftEngine's own
 * namespaced ids, such as `default:topaz`.
 *
 * CraftEngine loads its content after it enables and fires `CraftEngineReloadEvent` after the first
 * load and each reload; until then the source reports nothing. Read items from `onLoad`. List
 * CraftEngine under `softdepend` and shade this module, never CraftEngine itself: it is GPL-3.0.
 */
@SculkExperimental
public fun craftEngineItems(runtime: PaperRuntime): SculkResult<CustomItemSource> = IntegrationLoader.load(
    integration = "CraftEngine",
    probe = "net.momirealms.craftengine.bukkit.api.CraftEngineItems",
    anchor = CraftEngineIds::class.java,
    adapter = "CraftEngineAdapter",
    type = CustomItemSource::class.java,
    host = PaperIntegrationHost,
    arguments = listOf(PaperRuntime::class.java to runtime),
)

/** Converts between CraftEngine's ids, already namespaced, and keys. A vanilla key is never CraftEngine's. */
internal object CraftEngineIds {
    const val NAMESPACE: String = "craftengine"

    fun key(namespace: String, value: String): Key? =
        if (Key.parseableNamespace(namespace) && Key.parseableValue(value)) Key.key(namespace, value) else null

    fun custom(key: Key): Boolean = key.namespace() != Key.MINECRAFT_NAMESPACE
}
