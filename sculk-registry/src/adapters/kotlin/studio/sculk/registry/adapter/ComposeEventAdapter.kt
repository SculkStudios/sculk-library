package studio.sculk.registry.adapter

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType
import io.papermc.paper.registry.RegistryBuilder
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.event.RegistryComposeEvent
import io.papermc.paper.registry.event.WritableRegistry
import io.papermc.paper.registry.tag.Tag
import io.papermc.paper.registry.tag.TagKey
import org.bukkit.Keyed
import studio.sculk.registry.ComposeAdapter
import studio.sculk.registry.ComposeTags
import studio.sculk.registry.RegistryEventLookup

/**
 * Paper 1.21.11 and later: new entries are added in `RegistryComposeEvent`, reached by registry key
 * from 26.4 and through the registry's `RegistryEvents` field before. Instantiated by name only.
 */
internal class ComposeEventAdapter : ComposeAdapter {
    override fun <T : Any, B : RegistryBuilder<T>> compose(
        context: BootstrapContext,
        registry: RegistryKey<T>,
        action: (WritableRegistry<T, B>, ComposeTags) -> Unit,
    ) {
        val handler = eventType<T, B>(registry).newHandler { event ->
            val tags = object : ComposeTags {
                override fun <V : Keyed> tag(key: TagKey<V>): Tag<V> = event.getOrCreateTag(key)
            }
            action(event.registry(), tags)
        }
        context.lifecycleManager.registerEventHandler(handler)
    }

    private fun <T : Any, B : RegistryBuilder<T>> eventType(
        registry: RegistryKey<T>,
    ): LifecycleEventType.Prioritizable<BootstrapContext, RegistryComposeEvent<T, B>> {
        // The provider lookup also refuses a registry this server cannot write.
        val provider = RegistryEventLookup.provider<T, B>(registry)
        val byKey = RegistryEventLookup.composeByKey ?: return provider.compose()

        // Paper's compose event for a registry key is typed by that registry.
        @Suppress("UNCHECKED_CAST")
        return byKey.invoke(null, registry) as LifecycleEventType.Prioritizable<BootstrapContext, RegistryComposeEvent<T, B>>
    }
}
