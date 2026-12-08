package studio.sculk.registry

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.tag.TagKey
import io.papermc.paper.tag.TagEntry
import net.kyori.adventure.key.Key
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * Additions to the tags of one registry, collected by [registerTags]. Each tag gets its entries
 * appended to what datapacks gave it, or is created when none did. Entries are optional, as in a
 * datapack's `"required": false`: an entry the server does not have is left out rather than
 * breaking the whole tag, so read the tag back with [Registries.tag] to catch a typo.
 */
@SculkExperimental
public class TagChanges<T : Any> internal constructor(public val registry: RegistryKey<T>) {
    internal val additions = LinkedHashMap<TagKey<T>, MutableList<TagEntry<T>>>()

    /** Adds [entries] to [tag]. */
    public fun add(tag: TagKey<T>, vararg entries: TypedKey<T>) {
        require(entries.isNotEmpty()) { "add at least one entry to ${tag.key().asString()}" }
        additions.getOrPut(tag) { mutableListOf() } += entries.map { TagEntry.valueEntry(it, false) }
    }

    /** Adds the entries [entries] to the tag [tag] of this registry. */
    public fun add(tag: Key, vararg entries: Key) {
        add(TagKey.create(registry, tag), *entries.map { TypedKey.create(registry, it) }.toTypedArray())
    }

    /** Adds every entry of the tags [tags] to [tag], as `#namespace:tag` in a datapack does. */
    public fun include(tag: TagKey<T>, vararg tags: TagKey<T>) {
        require(tags.isNotEmpty()) { "include at least one tag in ${tag.key().asString()}" }
        additions.getOrPut(tag) { mutableListOf() } += tags.map { TagEntry.tagEntry(it, false) }
    }

    /** Adds every entry of the tags [tags] of this registry to the tag [tag]. */
    public fun include(tag: Key, vararg tags: Key) {
        include(TagKey.create(registry, tag), *tags.map { TagKey.create(registry, it) }.toTypedArray())
    }
}

/**
 * Adds to the tags of [registry] while the server loads its data, and again on every
 * `/minecraft:reload`, through Paper's `LifecycleEvents.TAGS`. Called from a `PluginBootstrap`
 * (a `paper-plugin.yml` plugin), so the tags hold the additions from the first world load on:
 *
 * ```kotlin
 * context.registerTags(RegistryKey.ENCHANTMENT) {
 *     add(Key.key("minecraft:in_enchanting_table"), Key.key("shop:lifesteal"))
 * }
 * ```
 *
 * Returns [SculkFailure.UnsupportedCapability] when this server cannot change [registry]'s tags
 * this way; a datapack ([discoverDatapack]) still can. Throws [IllegalArgumentException] when
 * [changes] adds nothing.
 */
@SculkExperimental
public fun <T : Any> BootstrapContext.registerTags(registry: RegistryKey<T>, changes: TagChanges<T>.() -> Unit): SculkResult<Unit> {
    val plan = TagChanges(registry).apply(changes)
    require(plan.additions.isNotEmpty()) { "the tag changes for ${registry.key().asString()} add nothing" }
    val additions = plan.additions.mapValues { (_, entries) -> entries.toList() }
    // Paper refuses registries whose tags it cannot change at the point the event type is asked for.
    val type = try {
        LifecycleEvents.TAGS.preFlatten(registry)
    } catch (refused: IllegalArgumentException) {
        return SculkFailure.UnsupportedCapability("Tags of ${registry.key().asString()}", refused.message ?: "Paper refused the registry")
    } catch (refused: UnsupportedOperationException) {
        return SculkFailure.UnsupportedCapability("Tags of ${registry.key().asString()}", refused.message ?: "Paper refused the registry")
    }
    lifecycleManager.registerEventHandler(type) { event ->
        val registrar = event.registrar()
        additions.forEach { (tag, entries) ->
            if (registrar.hasTag(tag)) registrar.addToTag(tag, entries) else registrar.setTag(tag, entries)
        }
    }
    return SculkResult.ok()
}
