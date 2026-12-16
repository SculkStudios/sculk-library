@file:OptIn(SculkInternal::class, SculkExperimental::class)

package studio.sculk.recipe

import io.papermc.paper.event.server.ServerResourcesReloadedEvent
import io.papermc.paper.potion.PotionMix
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.Tag
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.BrewEvent
import org.bukkit.inventory.BlastingRecipe
import org.bukkit.inventory.CampfireRecipe
import org.bukkit.inventory.FurnaceRecipe
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.Recipe
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.inventory.ShapelessRecipe
import org.bukkit.inventory.SmithingTransformRecipe
import org.bukkit.inventory.SmithingTrimRecipe
import org.bukkit.inventory.SmokingRecipe
import org.bukkit.inventory.StonecuttingRecipe
import org.bukkit.inventory.TransmuteRecipe
import org.bukkit.inventory.meta.trim.TrimPattern
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level

/**
 * Registers [RecipeSpec]s with the server for as long as a scope lives.
 *
 * Recipes are server-wide state: call [register] in the global context (the main thread on Paper,
 * the global region on Folia and Canvas), as a plugin's start does. Players see new recipes as
 * soon as they are registered. Closing the handle or scope removes them inline on the global owner
 * or during server shutdown. From any other context removal waits for the next global tick. A data pack
 * reload drops every plugin's recipes, and on some versions its potion mixes; those registered here are
 * added again as it ends.
 */
@SculkStable
public class Recipes internal constructor(
    private val plugin: Plugin,
    private val pluginScope: ResourceScope,
    private val tasks: OwnerTasks,
) {
    // Global owner only. A spec can be registered again, so only the registration identifies its removal.
    private class Registration(val spec: RecipeSpec)

    // In the order registered, which a reload adds them in again: of two potion mixes that match, the newest wins.
    private val installed = LinkedHashMap<NamespacedKey, Registration>()
    private val server: Server = plugin.server

    /** This instance's potion mixes, newest first as Paper tries them; empty where brewing is data-driven. */
    private val mixes = CopyOnWriteArrayList<Mix>()
    private val listening = AtomicBoolean()

    private val listener = object : Listener {
        // The reload left the server only its data packs' recipes. Before 26.3 it may have dropped the potion mixes too,
        // which a server cannot be asked for, so those are put back whether or not they are still there.
        @EventHandler
        fun onReload(@Suppress("UNUSED_PARAMETER") event: ServerResourcesReloadedEvent) {
            val lost = installed.values.map { it.spec }.filter { !it.isRecipe || server.getRecipe(it.key) == null }
            if (lost.isEmpty()) return
            lost.forEach { spec ->
                try {
                    if (!spec.isRecipe) remove(spec)
                    add(spec, send = false)
                } catch (failure: RuntimeException) {
                    plugin.logger.log(Level.SEVERE, "Recipe ${spec.key} could not be added again after the data packs reloaded", failure)
                }
            }
            server.updateRecipes()
        }

        // Paper 26.1 and 26.2 return an input without a potion type unchanged before trying plugin potion
        // mixes, so the stand brews and spends the ingredient but leaves the bottle as it was. Earlier Paper
        // tries plugin mixes first, so its result already differs from the input and is left alone.
        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        fun onBrew(event: BrewEvent) {
            val ingredient = event.contents.ingredient ?: return
            val results = event.results
            for (slot in results.indices) {
                val input = event.contents.getItem(slot) ?: continue
                if (input.isEmpty || results[slot] != input) continue
                val mix = mixes.firstOrNull { it.input.test(input) && it.ingredient.test(ingredient) } ?: continue
                results[slot] = mix.result.clone()
            }
        }
    }

    init {
        pluginScope.onClose {
            HandlerList.unregisterAll(listener)
            // Runtime shutdown can retire a removal queued before the plugin began closing.
            tasks.onGlobal { installed.values.toList().forEach(::unregister) }
        }
    }

    /**
     * Adds every one of [specs] and returns a handle that removes them, also run when [scope]
     * closes; by default that is the plugin's scope. Throws [IllegalArgumentException] when a key is taken, a tag or trim pattern does not
     * exist, or the server refuses a recipe; nothing stays registered in that case.
     */
    public fun register(vararg specs: RecipeSpec, scope: ResourceScope = pluginScope): SculkHandle {
        require(specs.map { it.key }.distinct().size == specs.size) { "each recipe key may appear once" }
        val added = mutableListOf<RecipeSpec>()
        try {
            specs.forEach { spec ->
                add(spec)
                added += spec
            }
            if (listening.compareAndSet(false, true)) server.pluginManager.registerEvents(listener, plugin)
        } catch (failure: RuntimeException) {
            added.forEach(::remove)
            throw failure
        }
        return own(added, scope)
    }

    internal fun own(added: List<RecipeSpec>, scope: ResourceScope): SculkHandle {
        val registrations = added.map { spec -> Registration(spec).also { installed[spec.key] = it } }
        return scope.ownedHandle {
            tasks.onGlobal { registrations.forEach(::unregister) }
        }
    }

    private fun unregister(registration: Registration) {
        val spec = registration.spec
        if (installed.remove(spec.key, registration)) remove(spec)
    }

    // A brewing spec is a potion mix, not a recipe, on servers without data-driven brewing.
    private val RecipeSpec.isRecipe: Boolean get() = this !is RecipeSpec.Brewing || BREWING_RECIPE != null

    private fun add(spec: RecipeSpec, send: Boolean = true) {
        val brewing = BREWING_RECIPE
        if (spec.isRecipe) {
            require(server.getRecipe(spec.key) == null) { "the recipe key ${spec.key} is already registered" }
        }
        val recipe: Recipe = when (spec) {
            is RecipeSpec.Brewing -> {
                val result = spec.result.create()
                if (brewing == null) {
                    val mix = Mix(spec.key, result, choice(spec.input), choice(spec.ingredient))
                    server.potionBrewer.addPotionMix(PotionMix(mix.key, mix.result, mix.input, mix.ingredient))
                    mixes.add(0, mix)
                    return
                }
                brewing.invoke(spec.key, result, choice(spec.input), choice(spec.ingredient)) as Recipe
            }

            is RecipeSpec.Shaped -> ShapedRecipe(spec.key, spec.result.create()).apply {
                shape(*spec.rows.toTypedArray())
                spec.keys.forEach { (symbol, ingredient) -> setIngredient(symbol, choice(ingredient)) }
                group = spec.group
                category = spec.category
            }

            is RecipeSpec.Shapeless -> ShapelessRecipe(spec.key, spec.result.create()).apply {
                spec.ingredients.forEach { addIngredient(choice(it)) }
                group = spec.group
                category = spec.category
            }

            is RecipeSpec.Cooking -> {
                val result = spec.result.create()
                val input = choice(spec.input)
                when (spec.cooker) {
                    RecipeSpec.Cooker.FURNACE -> FurnaceRecipe(spec.key, result, input, spec.experience, spec.ticks)
                    RecipeSpec.Cooker.BLASTING -> BlastingRecipe(spec.key, result, input, spec.experience, spec.ticks)
                    RecipeSpec.Cooker.SMOKING -> SmokingRecipe(spec.key, result, input, spec.experience, spec.ticks)
                    RecipeSpec.Cooker.CAMPFIRE -> CampfireRecipe(spec.key, result, input, spec.experience, spec.ticks)
                }.apply {
                    group = spec.group
                    category = spec.category
                }
            }

            is RecipeSpec.Stonecutting -> StonecuttingRecipe(spec.key, spec.result.create(), choice(spec.input)).apply {
                group = spec.group
            }

            is RecipeSpec.SmithingTransform ->
                SmithingTransformRecipe(
                    spec.key,
                    spec.result.create(),
                    choice(spec.template),
                    choice(spec.base),
                    choice(spec.addition),
                    spec.copyComponents,
                )

            is RecipeSpec.SmithingTrim -> trim(spec)

            is RecipeSpec.Transmute -> TransmuteRecipe(spec.key, spec.result, choice(spec.input), choice(spec.material)).apply {
                group = spec.group
                category = spec.category
            }
        }
        require(server.addRecipe(recipe, send)) { "the server refused recipe ${spec.key}" }
    }

    private fun remove(spec: RecipeSpec) {
        if (spec.isRecipe) {
            server.removeRecipe(spec.key, true)
        } else {
            server.potionBrewer.removePotionMix(spec.key)
            mixes.removeIf { it.key == spec.key }
        }
    }

    private fun trim(spec: RecipeSpec.SmithingTrim): Recipe {
        val withPattern = TRIM_WITH_PATTERN ?: return SmithingTrimRecipe(
            spec.key,
            choice(spec.template),
            choice(spec.base),
            choice(spec.addition),
            spec.copyComponents,
        )
        val patternKey = requireNotNull(spec.pattern) { "from Minecraft 1.21.5 a trim recipe names its pattern; ${spec.key} has none" }
        val pattern = requireNotNull(RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_PATTERN).get(patternKey)) {
            "no trim pattern $patternKey is registered"
        }
        return withPattern.invoke(
            spec.key,
            choice(spec.template),
            choice(spec.base),
            choice(spec.addition),
            pattern,
            spec.copyComponents,
        ) as Recipe
    }

    private fun choice(ingredient: Ingredient): RecipeChoice = when (ingredient) {
        is Ingredient.Items -> RecipeChoice.MaterialChoice(ingredient.materials.toList())

        is Ingredient.Tag -> RecipeChoice.MaterialChoice(
            requireNotNull(
                server.getTag(Tag.REGISTRY_ITEMS, NamespacedKey(ingredient.key.namespace(), ingredient.key.value()), Material::class.java),
            ) {
                "no item tag ${ingredient.key.asString()} exists"
            },
        )

        is Ingredient.Exact -> {
            val forgeable = ingredient.specs.firstOrNull(Ingredient::forgeable)
            require(forgeable == null) {
                "an exact ingredient must differ from a plain ${forgeable?.type} in more than a player can change (name, " +
                    "enchantments, damage, dye): give $forgeable an id, or a component an anvil cannot set"
            }
            val stacks = ingredient.specs.map { it.create() }
            EXACT_CHOICE?.let { it.invoke(stacks) as RecipeChoice } ?: RecipeChoice.ExactChoice(stacks)
        }
    }

    private class Mix(val key: NamespacedKey, val result: ItemStack, val input: RecipeChoice, val ingredient: RecipeChoice)

    private companion object {
        // From 26.3 brewing mixes are data-driven recipes; PotionBrewer's mixes remain for older servers.
        val BREWING_RECIPE: MethodHandle? = runCatching {
            MethodHandles.publicLookup().findConstructor(
                Class.forName("org.bukkit.inventory.BrewingRecipe"),
                MethodType.methodType(
                    Void.TYPE,
                    NamespacedKey::class.java,
                    ItemStack::class.java,
                    RecipeChoice::class.java,
                    RecipeChoice::class.java,
                ),
            )
        }.getOrNull()

        // Paper 26.2 added this factory and marked the constructor, all that 1.21.4 has, for removal.
        val EXACT_CHOICE: MethodHandle? = runCatching {
            MethodHandles.publicLookup().findStatic(
                RecipeChoice::class.java,
                "exactChoice",
                MethodType.methodType(RecipeChoice.ExactChoice::class.java, List::class.java),
            )
        }.getOrNull()

        // From 1.21.5 a trim recipe takes its pattern; the constructor does not exist on 1.21.4.
        val TRIM_WITH_PATTERN: MethodHandle? = runCatching {
            MethodHandles.publicLookup().findConstructor(
                SmithingTrimRecipe::class.java,
                MethodType.methodType(
                    Void.TYPE,
                    NamespacedKey::class.java,
                    RecipeChoice::class.java,
                    RecipeChoice::class.java,
                    RecipeChoice::class.java,
                    TrimPattern::class.java,
                    Boolean::class.javaPrimitiveType,
                ),
            )
        }.getOrNull()
    }
}

/** The [Recipes] of [runtime]'s plugin: made on the first call, the same instance on every later one. */
@SculkStable
public fun Recipes(runtime: PaperRuntime): Recipes = runtime.service(Recipes::class) {
    Recipes(runtime.plugin, runtime.scope.resources, runtime.ownerTasks)
}
