package studio.sculk.nexo

import net.kyori.adventure.key.Key
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import studio.sculk.item.CustomItemSource
import studio.sculk.paper.PaperIntegrationHost
import studio.sculk.paper.PaperRuntime

/**
 * Nexo's items, blocks and furniture as a [CustomItemSource] (ADR-0040), when Nexo is installed and
 * enabled; otherwise a `SculkFailure.MissingIntegration`. Ids are `nexo:<item id>`.
 *
 * Nexo loads its items asynchronously after it enables and fires `NexoItemsLoadedEvent`; until then
 * the source reports nothing. Read items from `onLoad`. List Nexo under `softdepend` and shade this
 * module, never Nexo itself: its API is proprietary.
 */
@SculkExperimental
public fun nexoItems(runtime: PaperRuntime): SculkResult<CustomItemSource> = IntegrationLoader.load(
    integration = "Nexo",
    probe = "com.nexomc.nexo.api.NexoItems",
    anchor = NexoIds::class.java,
    adapter = "NexoAdapter",
    type = CustomItemSource::class.java,
    host = PaperIntegrationHost,
    arguments = listOf(PaperRuntime::class.java to runtime),
)

/** Nexo's plain item ids as `nexo:` keys and back. An id that is not a valid key value has no key. */
internal object NexoIds {
    const val NAMESPACE: String = "nexo"

    fun key(id: String): Key? = if (Key.parseableValue(id)) Key.key(NAMESPACE, id) else null

    fun id(key: Key): String? = if (key.namespace() == NAMESPACE) key.value() else null
}
