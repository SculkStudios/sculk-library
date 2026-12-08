package studio.sculk.registry

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.registry.RegistryBuilder
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.event.WritableRegistry
import io.papermc.paper.registry.tag.Tag
import io.papermc.paper.registry.tag.TagKey
import org.bukkit.Keyed

/**
 * Paper 1.21.4: new entries are added in `RegistryFreezeEvent`, which later versions replaced with
 * `RegistryComposeEvent`. Only [RegistryAdapters] instantiates this, and only where `compose()`
 * does not exist.
 */
internal class FreezeEventAdapter : ComposeAdapter {
    override fun <T : Any, B : RegistryBuilder<T>> compose(
        context: BootstrapContext,
        registry: RegistryKey<T>,
        action: (WritableRegistry<T, B>, ComposeTags) -> Unit,
    ) {
        val handler = RegistryEventLookup.provider<T, B>(registry).freeze().newHandler { event ->
            val tags = object : ComposeTags {
                override fun <V : Keyed> tag(key: TagKey<V>): Tag<V> = event.getOrCreateTag(key)
            }
            action(event.registry(), tags)
        }
        context.lifecycleManager.registerEventHandler(handler)
    }
}
