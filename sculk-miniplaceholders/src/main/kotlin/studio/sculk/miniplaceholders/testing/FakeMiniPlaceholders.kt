package studio.sculk.miniplaceholders.testing

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.miniplaceholders.ImportedTags
import studio.sculk.miniplaceholders.MiniPlaceholdersBridge
import studio.sculk.placeholder.PlaceholderKey
import studio.sculk.placeholder.PlaceholderRegistry
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * A [MiniPlaceholdersBridge] for tests that need no MiniPlaceholders on the class path. Imported tags
 * answer the components given to [set], for everyone or for one audience's `Identity.UUID`; they
 * take no arguments, and the fake has no relational values, so a tag with arguments throws rather
 * than guess. As on the real one, click, hover and insertion are removed from a value unless the tag
 * belongs to an expansion in [trustedExpansions] (the part of the tag before its first `_`).
 * [export] records which namespaces are exported, refusing what the real one refuses.
 *
 * MiniPlaceholders's API is a plain library: a test that wants real expansions can call
 * `miniPlaceholders()` with it on the test class path instead. Thread-safe.
 */
@SculkExperimental
public class FakeMiniPlaceholders(private val trustedExpansions: Set<String> = emptySet()) : MiniPlaceholdersBridge {
    private val values = ConcurrentHashMap<Pair<String, UUID?>, Component>()
    private val exports = ConcurrentHashMap<String, PlaceholderRegistry>()

    /** Makes `<tag>` resolve to [value] for [audience], or for everyone when null. */
    public fun set(tag: String, value: Component, audience: UUID? = null) {
        values[tag to audience] = value
    }

    /** The keys each open export holds now, by namespace, those registered after the export included. */
    public val exported: Map<String, List<PlaceholderKey>> get() = exports.mapValues { (namespace, registry) -> keys(registry, namespace) }

    override fun export(registry: PlaceholderRegistry, namespace: String): SculkResult<SculkHandle> {
        if (keys(registry, namespace).isEmpty()) {
            return SculkFailure.InvalidInput("MiniPlaceholders expansion", "a namespace with placeholders", namespace)
        }
        if (exports.putIfAbsent(namespace, registry) != null) {
            return SculkFailure.InvalidInput("MiniPlaceholders expansion", "a name no other expansion holds", namespace)
        }
        return SculkResult.success(SculkHandle.once { exports.remove(namespace) })
    }

    private fun keys(registry: PlaceholderRegistry, namespace: String): List<PlaceholderKey> =
        registry.registered.map { it.key }.filter { it.namespace == namespace }

    override fun resolver(): TagResolver = Values(null)

    override fun resolver(audience: Audience): TagResolver = Values(audience.get(Identity.UUID).orElse(null))

    override fun resolver(viewer: Audience, target: Audience): TagResolver = Values(target.get(Identity.UUID).orElse(null))

    private inner class Values(private val audience: UUID?) : TagResolver {
        private fun find(name: String): Component? = audience?.let { values[name to it] } ?: values[name to null]

        override fun has(name: String): Boolean = find(name) != null

        override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? {
            val value = find(name) ?: return null
            check(!arguments.hasNext()) { "FakeMiniPlaceholders values take no arguments, but <$name> had some." }
            return ImportedTags.sanitize(Tag.selfClosingInserting(value), name.substringBefore('_') in trustedExpansions)
        }
    }
}
