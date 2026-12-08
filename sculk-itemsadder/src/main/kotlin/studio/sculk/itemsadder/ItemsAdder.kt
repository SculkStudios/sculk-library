package studio.sculk.itemsadder

import net.kyori.adventure.key.Key
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import studio.sculk.item.CustomItemSource
import studio.sculk.paper.PaperIntegrationHost
import studio.sculk.paper.PaperRuntime

/**
 * ItemsAdder's items, blocks and furniture as a [CustomItemSource] (ADR-0040), when ItemsAdder is
 * installed and enabled; otherwise a `SculkFailure.MissingIntegration`. Ids are ItemsAdder's own
 * namespaced ids, such as `iasurvival:ruby`.
 *
 * ItemsAdder loads its data asynchronously and fires `ItemsAdderLoadDataEvent` after the first load
 * and each reload; until then the source reports nothing. Read items from `onLoad`. List ItemsAdder
 * under `softdepend` and shade this module, never ItemsAdder itself.
 */
@SculkExperimental
public fun itemsAdderItems(runtime: PaperRuntime): SculkResult<CustomItemSource> = IntegrationLoader.load(
    integration = "ItemsAdder",
    probe = "dev.lone.itemsadder.api.CustomStack",
    anchor = ItemsAdderIds::class.java,
    adapter = "ItemsAdderAdapter",
    type = CustomItemSource::class.java,
    host = PaperIntegrationHost,
    arguments = listOf(PaperRuntime::class.java to runtime),
)

/** ItemsAdder's `namespace:id` strings as keys. An id that is not a valid key has none. */
internal object ItemsAdderIds {
    const val NAMESPACE: String = "itemsadder"

    @Suppress("PatternValidation") // Checked by parseable first.
    fun key(id: String): Key? = if (Key.parseable(id) && ':' in id) Key.key(id) else null

    fun id(key: Key): String? = if (key.namespace() == Key.MINECRAFT_NAMESPACE) null else key.asString()
}
