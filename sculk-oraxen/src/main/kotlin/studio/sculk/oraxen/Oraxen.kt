package studio.sculk.oraxen

import net.kyori.adventure.key.Key
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import studio.sculk.item.CustomItemSource
import studio.sculk.paper.PaperIntegrationHost
import studio.sculk.paper.PaperRuntime

/**
 * Oraxen's items, blocks and furniture as a [CustomItemSource] (ADR-0040), when Oraxen is installed
 * and enabled; otherwise a `SculkFailure.MissingIntegration`. Ids are `oraxen:<item id>`.
 *
 * Oraxen loads its items asynchronously after it enables and fires `OraxenItemsLoadedEvent`; until
 * then the source reports nothing. Read items from `onLoad`. List Oraxen under `softdepend` and shade
 * this module, never Oraxen itself: the Oraxen License forbids redistributing it.
 */
@SculkExperimental
public fun oraxenItems(runtime: PaperRuntime): SculkResult<CustomItemSource> = IntegrationLoader.load(
    integration = "Oraxen",
    probe = "io.th0rgal.oraxen.api.OraxenItems",
    anchor = OraxenIds::class.java,
    adapter = "OraxenAdapter",
    type = CustomItemSource::class.java,
    host = PaperIntegrationHost,
    arguments = listOf(PaperRuntime::class.java to runtime),
)

/** Oraxen's plain item ids as `oraxen:` keys and back. An id that is not a valid key value has no key. */
internal object OraxenIds {
    const val NAMESPACE: String = "oraxen"

    fun key(id: String): Key? = if (Key.parseableValue(id)) Key.key(NAMESPACE, id) else null

    fun id(key: Key): String? = if (key.namespace() == NAMESPACE) key.value() else null
}
