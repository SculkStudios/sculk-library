package studio.sculk.registry.adapter

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.registry.RegistryBuilder
import io.papermc.paper.registry.event.RegistryEventProvider
import io.papermc.paper.registry.event.WritableRegistry
import io.papermc.paper.registry.tag.Tag
import io.papermc.paper.registry.tag.TagKey
import org.bukkit.Keyed
import studio.sculk.registry.ComposeAdapter
import studio.sculk.registry.ComposeTags

/** Paper 1.21.11 and later: new entries are added in `RegistryComposeEvent`. Instantiated by name only. */
internal class ComposeEventAdapter : ComposeAdapter {
    override fun <T : Any, B : RegistryBuilder<T>> compose(
        context: BootstrapContext,
        provider: RegistryEventProvider<T, B>,
        action: (WritableRegistry<T, B>, ComposeTags) -> Unit,
    ) {
        val handler = provider.compose().newHandler { event ->
            val tags = object : ComposeTags {
                override fun <V : Keyed> tag(key: TagKey<V>): Tag<V> = event.getOrCreateTag(key)
            }
            action(event.registry(), tags)
        }
        context.lifecycleManager.registerEventHandler(handler)
    }
}
