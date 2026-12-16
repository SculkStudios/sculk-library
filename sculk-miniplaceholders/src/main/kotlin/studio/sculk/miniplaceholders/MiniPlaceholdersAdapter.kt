package studio.sculk.miniplaceholders

import io.github.miniplaceholders.api.Expansion
import io.github.miniplaceholders.api.MiniPlaceholders
import io.github.miniplaceholders.api.resolver.AudienceTagResolver
import io.github.miniplaceholders.api.resolver.RelationalTagResolver
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.placeholder.AudiencePlaceholder
import studio.sculk.placeholder.GlobalPlaceholder
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.RelationalPlaceholder
import studio.sculk.placeholder.SculkPlaceholder
import io.github.miniplaceholders.api.placeholder.AudiencePlaceholder as MpAudiencePlaceholder
import io.github.miniplaceholders.api.placeholder.GlobalPlaceholder as MpGlobalPlaceholder
import io.github.miniplaceholders.api.placeholder.RelationalPlaceholder as MpRelationalPlaceholder

/** The [MiniPlaceholdersBridge] over the real API; loaded by name only once MiniPlaceholders's classes are present. */
internal class MiniPlaceholdersAdapter(private val trusted: Set<String>) : MiniPlaceholdersBridge {
    override fun export(registry: PlaceholderRegistry, namespace: String): SculkResult<SculkHandle> {
        val export = FollowingExpansion(registry, namespace)
        if (export.names().isEmpty()) {
            return SculkFailure.InvalidInput(
                "MiniPlaceholders expansion",
                "a namespace with placeholders",
                namespace,
            )
        }
        if (!export.follow()) {
            return SculkFailure.InvalidInput("MiniPlaceholders expansion", "a name no other expansion holds", namespace)
        }
        val following = registry.onRegister { if (it.key.namespace == namespace) export.follow() }
        // For one registered since the first look and before the listener.
        export.follow()
        return SculkResult.success(
            SculkHandle.once {
                following.close()
                export.close()
            },
        )
    }

    override fun resolver(): TagResolver = Imported(null, null, trusted)

    override fun resolver(audience: Audience): TagResolver = Imported(audience, null, trusted)

    override fun resolver(viewer: Audience, target: Audience): TagResolver = Imported(target, viewer to target, trusted)
}

/**
 * The placeholders of [namespace] as a MiniPlaceholders expansion. One never gains a name, so [follow] puts a new one in its
 * place when the registry has a placeholder the last lacked. A closed placeholder's tag resolves to nothing meanwhile.
 */
private class FollowingExpansion(private val registry: PlaceholderRegistry, private val namespace: String) {
    private var expansion: Expansion? = null
    private var held: Set<Pair<String, Class<*>>> = emptySet()
    private var closed = false

    fun names(): List<SculkPlaceholder<*>> = registry.registered.filter { it.key.namespace == namespace }

    /** Brings the expansion up to date; false when another plugin's holds the name, which is left alone. */
    @Synchronized
    fun follow(): Boolean {
        if (closed) return true
        val placeholders = names()
        val wanted = placeholders.mapTo(HashSet()) { it.key.name to it.javaClass }
        if (expansion != null && held.containsAll(wanted)) return true
        val next = build(placeholders)
        // Two expansions of one name are equal, so the old one has to go before the new one is accepted.
        leave()
        try {
            next.register()
        } catch (_: IllegalStateException) {
            return false
        }
        expansion = next
        held = wanted
        return true
    }

    @Synchronized
    fun close() {
        closed = true
        leave()
    }

    private fun leave() {
        // By identity: another plugin's expansion of this name is equal to this one.
        expansion?.let { if (MiniPlaceholders.expansionByName(namespace) === it) it.unregister() }
        expansion = null
    }

    private fun build(placeholders: List<SculkPlaceholder<*>>): Expansion {
        val builder = Expansion.builder(namespace).author("Sculk Studio")
        placeholders.forEach { placeholder ->
            val tag = placeholder.key.tag
            when (placeholder) {
                is GlobalPlaceholder<*> -> builder.globalPlaceholder(placeholder.key.name) { arguments, ctx ->
                    registry.resolver().resolve(tag, arguments, ctx)
                }

                is AudiencePlaceholder<*> -> builder.audiencePlaceholder(placeholder.key.name) { audience, arguments, ctx ->
                    registry.resolver(audience).resolve(tag, arguments, ctx)
                }

                is RelationalPlaceholder<*> -> builder.relationalPlaceholder(placeholder.key.name) { viewer, target, arguments, ctx ->
                    registry.resolver(viewer, target).resolve(tag, arguments, ctx)
                }
            }
        }
        return builder.build()
    }
}

/**
 * Every registered expansion's placeholders for one render. Expansions are read at each tag, so one
 * registered after the resolver was made still resolves.
 */
private class Imported(private val audience: Audience?, private val pair: Pair<Audience, Audience>?, private val trusted: Set<String>) :
    TagResolver {
    override fun has(name: String): Boolean = find(name) != null

    override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? {
        val (expansion, tag) = find(name) ?: return null
        return ImportedTags.sanitize(tag(arguments, ctx), expansion in trusted)
    }

    /** The expansion holding [name], and how to resolve it. */
    private fun find(name: String): Pair<String, (ArgumentQueue, Context) -> Tag?>? {
        for (expansion in MiniPlaceholders.expansionsAvailable()) {
            val prefix = expansion.name() + "_"
            if (!name.startsWith(prefix)) continue
            val placeholder = name.substring(prefix.length)
            val global: MpGlobalPlaceholder? = expansion.globalPlaceholderByName(placeholder)
            if (global != null) return expansion.name() to { arguments, ctx -> global.resolver().tag(arguments, ctx) }
            val target = audience
            if (target != null) {
                val found: MpAudiencePlaceholder<*>? = expansion.audiencePlaceholderByName(placeholder)
                // A null targetClass() accepts any audience; otherwise it was checked here, so the cast holds.
                if (found != null && found.targetClass()?.isInstance(target) != false) {
                    @Suppress("UNCHECKED_CAST")
                    val resolver = found.resolver() as AudienceTagResolver<Audience>
                    return expansion.name() to { arguments, ctx -> resolver.tag(target, arguments, ctx) }
                }
            }
            // MiniPlaceholders writes relational tags as <expansion_rel_name>.
            if (!placeholder.startsWith(RELATIONAL_PREFIX)) continue
            val (viewer, other) = pair ?: continue
            val found: MpRelationalPlaceholder<*>? = expansion.relationalPlaceholderByName(placeholder.removePrefix(RELATIONAL_PREFIX))
            val type: Class<*>? = found?.targetClass()
            if (found != null && (type == null || (type.isInstance(viewer) && type.isInstance(other)))) {
                // Both audiences were checked against targetClass() above, so the cast holds.
                @Suppress("UNCHECKED_CAST")
                val resolver = found.resolver() as RelationalTagResolver<Audience>
                return expansion.name() to { arguments, ctx -> resolver.tag(viewer, other, arguments, ctx) }
            }
        }
        return null
    }

    private companion object {
        const val RELATIONAL_PREFIX = "rel_"
    }
}
