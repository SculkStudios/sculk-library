@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import net.kyori.adventure.key.Key
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.execution.SculkScope
import studio.sculk.flatMap
import studio.sculk.getOrNull
import studio.sculk.map
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import studio.sculk.pdc.read
import studio.sculk.registry.RegistryNames
import studio.sculk.text.Text
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A source of custom items another plugin defines, such as Nexo, Oraxen or ItemsAdder. Ids are
 * namespaced by [namespace] (`nexo:ruby_sword`).
 */
@SculkStable
public interface CustomItemProvider {
    /** The namespace this provider's ids use. */
    public val namespace: String

    /** A new stack of the item [id], or null when the provider has no such item. Any thread. */
    public fun create(id: Key, amount: Int): ItemStack?

    /** The id of the custom item [stack] is, or null when it is not one of this provider's. Any thread. */
    public fun identify(stack: ItemStack): Key?
}

/**
 * The [CustomItems] of [runtime]'s plugin: made on the first call, the same instance on every later one,
 * and living as long as the runtime.
 */
@SculkStable
public fun CustomItems(runtime: PaperRuntime): CustomItems = runtime.service(CustomItems::class) { CustomItems(runtime.scope) }

/**
 * Every custom item a plugin knows: its own [ItemSpec]s with an [ItemSpec.id], and those of the
 * registered [CustomItemProvider]s. One per plugin, from `CustomItems(runtime)`. Thread-safe.
 *
 * ```kotlin
 * val items = CustomItems(sculk)
 * items.define(blade)                               // blade.id = shop:sculk_blade
 * val stack = items.create(Key.key("shop:sculk_blade")).getOrThrow()
 * items.identify(stack)                              // shop:sculk_blade
 * ```
 */
@SculkStable
public class CustomItems internal constructor(private val pluginScope: SculkScope) {
    private val specs = ConcurrentHashMap<Key, ItemSpec>()
    private val providers = CopyOnWriteArrayList<CustomItemProvider>()

    /**
     * Makes [spec] available by its id until [scope], the plugin's by default, closes or the returned
     * handle is closed. A second definition of one id is a wiring bug and throws [IllegalStateException].
     */
    public fun define(spec: ItemSpec, scope: SculkScope = pluginScope): SculkHandle {
        val id = requireNotNull(spec.id) { "a custom item needs an id; set ItemSpec.id" }
        check(specs.putIfAbsent(id, spec) == null) { "custom item $id is defined twice" }
        return scope.resources.handle { specs.remove(id, spec) }
    }

    /** Adds [provider] until [scope], the plugin's by default, closes or the returned handle is closed. */
    public fun register(provider: CustomItemProvider, scope: SculkScope = pluginScope): SculkHandle {
        providers += provider
        return scope.resources.handle { providers.remove(provider) }
    }

    /** The spec defined as [id], or null when none is. */
    public fun spec(id: Key): ItemSpec? = specs[id]

    /**
     * A new stack of [amount] of [id], from a defined spec, its name and lore rendered by [text], or
     * from the provider of its namespace, which renders its own. An [SculkFailure.InvalidInput] when
     * none knows the id, the amount is outside 1 to the item's stack size, or the server cannot build
     * the spec, and an [SculkFailure.UnsupportedCapability] when the spec sets a component this server
     * does not have (see [ItemSpec.check]), as all of these may come from configuration. An
     * [ItemsNotLoaded] when no provider has the id and a [CustomItemSource] that could has not loaded
     * yet. Any thread.
     */
    @OptIn(SculkExperimental::class)
    public fun create(id: Key, amount: Int = 1, text: Text = Text.DEFAULT): SculkResult<ItemStack> {
        if (amount !in 1..ItemSpec.MAX_STACK) return invalidAmount(id, amount, ItemSpec.MAX_STACK)
        specs[id]?.let { spec ->
            val most = spec.maxStackSize ?: ItemSpec.MAX_STACK
            if (amount > most) return invalidAmount(id, amount, most)
            val sized = if (spec.amount == amount) spec else spec.with { this.amount = amount }
            return sized.check().map { it.create(text) }
        }
        val candidates = providers.filter { it.answersFor(id) }
        candidates.firstNotNullOfOrNull { it.create(id, amount) }?.let { return SculkResult.success(it) }
        candidates.filterIsInstance<CustomItemSource>().firstOrNull { !it.isLoaded }?.let { return ItemsNotLoaded(it.plugin) }
        val closest = RegistryNames.closest(id.asString(), specs.keys.map { it.asString() }, 3)
        return SculkFailure.InvalidInput(
            "custom item",
            "a defined or provided item id",
            id.asString(),
            closest.takeIf { it.isNotEmpty() }?.let { "Did you mean ${it.joinToString(" or ")}?" },
        )
    }

    /**
     * A new stack of [amount] of the item [ref] names: a vanilla item, or as [create] by id. A vanilla
     * id the server does not know, or that is not an item, is an [SculkFailure.InvalidInput]. Any thread.
     */
    @SculkExperimental
    public fun create(ref: ItemRef, amount: Int = 1, text: Text = Text.DEFAULT): SculkResult<ItemStack> {
        if (!ref.isVanilla) return create(ref.key, amount, text)
        val material = Material.matchMaterial(ref.key.asString())
            ?.takeIf { it.isItem && !it.isAir }
            ?: return SculkFailure.InvalidInput(
                "item",
                "an item this server knows",
                ref.toString(),
                (VanillaItems.names.resolve(ref.key.asString()) as? SculkFailure)?.hint,
            )
        if (amount !in 1..material.maxStackSize) return invalidAmount(ref.key, amount, material.maxStackSize)
        return SculkResult.success(ItemStack(material, amount))
    }

    /**
     * Tries to make one of each item [ids] names, as [create] by [ItemRef] would, so ids read from
     * configuration are checked once at startup or by a doctor rather than when a player is owed one.
     * An id that does not parse, that nothing knows, or whose stack cannot be built is in
     * [ItemProbe.broken]; one whose plugin has not loaded its items yet is in [ItemProbe.untried],
     * never broken, since it may exist a moment later. Any thread, as [create].
     */
    @SculkExperimental
    public fun probe(ids: Collection<String>): ItemProbe {
        val broken = linkedMapOf<String, SculkFailure>()
        val untried = linkedSetOf<String>()
        val loading = linkedSetOf<String>()
        for (id in ids.distinct()) {
            val made = ItemRef.parse(id).flatMap { ref -> SculkResult.catching("make the item $id") { create(ref, 1) }.flatMap { it } }
            when (made) {
                is SculkResult.Success -> Unit

                is ItemsNotLoaded -> {
                    untried += id
                    loading += made.plugin
                }

                is SculkFailure -> broken[id] = made
            }
        }
        return ItemProbe(broken, untried, loading.toList())
    }

    /**
     * The item [stack] is, as a reference: its custom id when it has one, otherwise its vanilla type; null for an
     * empty stack. Reads [stack] on the calling thread, as [identify] does.
     */
    @SculkExperimental
    public fun ref(stack: ItemStack): ItemRef? {
        if (stack.isEmpty) return null
        return ItemRef.of(identify(stack) ?: stack.type.key)
    }

    /**
     * Whether [stack] is the item [ref] names. A vanilla reference never matches a custom item of that type.
     * Reads [stack] on the calling thread, as [identify] does.
     */
    @SculkExperimental
    public fun matches(stack: ItemStack, ref: ItemRef): Boolean = ref(stack) == ref

    // A source with its own namespaces (ItemsAdder, CraftEngine) answers for any id but vanilla ones.
    @OptIn(SculkExperimental::class)
    private fun CustomItemProvider.answersFor(id: Key): Boolean =
        namespace == id.namespace() || (this is CustomItemSource && ownNamespaces && id.namespace() != Key.MINECRAFT_NAMESPACE)

    private fun invalidAmount(id: Key, amount: Int, most: Int): SculkFailure =
        SculkFailure.InvalidInput("amount of ${id.asString()}", "1 to $most", amount.toString())

    /**
     * The custom item id of [stack]: Sculk's own mark first, then each provider in registration order.
     * Null for an empty stack or a vanilla item no provider claims.
     * Reads [stack] on the calling thread: any thread for a stack of its own, the owner's thread for one in a
     * live inventory.
     */
    public fun identify(stack: ItemStack): Key? {
        if (stack.isEmpty) return null
        stack.read(ItemCompiler.ID).getOrNull()?.let { return it }
        return providers.firstNotNullOfOrNull { it.identify(stack) }
    }

    private fun ResourceScope.handle(remove: () -> Unit): SculkHandle {
        val removal = SculkHandle.once(remove)
        val owned = onClose(removal::close)
        return SculkHandle.once {
            owned.close()
            removal.close()
        }
    }
}
