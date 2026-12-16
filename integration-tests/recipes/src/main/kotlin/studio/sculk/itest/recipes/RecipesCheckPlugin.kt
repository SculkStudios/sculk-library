package studio.sculk.itest.recipes

import io.papermc.paper.datacomponent.DataComponentTypes
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.BrewingStand
import org.bukkit.inventory.BlastingRecipe
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.SmithingTransformRecipe
import org.bukkit.inventory.SmithingTrimRecipe
import org.bukkit.inventory.StonecuttingRecipe
import org.bukkit.inventory.TransmuteRecipe
import org.bukkit.plugin.java.JavaPlugin
import studio.sculk.ResourceScope
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.Sculk
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.SkipScenario
import studio.sculk.itest.harness.awaitValue
import studio.sculk.recipe.Ingredient
import studio.sculk.recipe.RecipeSpec
import studio.sculk.recipe.Recipes
import studio.sculk.recipe.shaped
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Registers one recipe of every type, crafts with the crafting ones through Paper's
 * `craftItemResult`, checks the rest by lookup, removes them all with their scope, brews in a real
 * brewing stand, writes `results.properties` and stops the server.
 */
class RecipesCheckPlugin : JavaPlugin() {
    private val results = Scenarios()
    private val plain = PlainTextComponentSerializer.plainText()
    private fun key(name: String) = NamespacedKey(this, name)

    private val blade = item(Material.DIAMOND_SWORD) { name = "Sculk Blade" }
    private val token = item(Material.PAPER) {
        name = "Shop Token"
        id = Key.key("sculk-itest:token")
    }
    private val dust = item(Material.ECHO_SHARD) {
        name = "Sculk Dust"
        id = Key.key("sculk-itest:dust")
    }

    private lateinit var sculk: PaperRuntime

    override fun onEnable() {
        sculk = Sculk.attach(this)
        server.globalRegionScheduler.run(this) { check() }
    }

    override fun onDisable() {
        sculk.close()
    }

    private fun check() {
        val recipes = Recipes(sculk)
        val scope = ResourceScope.root("recipes-check")
        val specs = listOf(
            shaped(key("blade"), blade) {
                rows("E", "E", "S")
                key('E', Ingredient.of(Material.ECHO_SHARD))
                key('S', Ingredient.of(Material.STICK))
            },
            RecipeSpec.Shapeless(key("gravel"), item(Material.GRAVEL) { amount = 4 }, listOf(Ingredient.of(Material.FLINT), Ingredient.of(Material.ECHO_SHARD))),
            shaped(key("planked"), item(Material.BARREL)) {
                rows("PE")
                key('P', Ingredient.tag(Key.key("minecraft:planks")))
                key('E', Ingredient.of(Material.ECHO_SHARD))
            },
            RecipeSpec.Shapeless(key("redeem"), item(Material.EMERALD), listOf(Ingredient.exact(token), Ingredient.of(Material.ECHO_SHARD))),
            RecipeSpec.Cooking(key("blast"), RecipeSpec.Cooker.BLASTING, Ingredient.of(Material.ECHO_SHARD), item(Material.AMETHYST_SHARD)),
            RecipeSpec.Stonecutting(key("cut"), Ingredient.of(Material.ECHO_SHARD), item(Material.AMETHYST_SHARD) { amount = 2 }),
            RecipeSpec.SmithingTransform(
                key("upgrade"),
                Ingredient.of(Material.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                Ingredient.of(Material.IRON_SWORD),
                Ingredient.of(Material.ECHO_SHARD),
                blade,
            ),
            RecipeSpec.SmithingTrim(
                key("trim"),
                Ingredient.of(Material.SENTRY_ARMOR_TRIM_SMITHING_TEMPLATE),
                Ingredient.of(Material.IRON_CHESTPLATE),
                Ingredient.of(Material.ECHO_SHARD),
                pattern = Key.key("minecraft:sentry"),
            ),
            RecipeSpec.Transmute(key("dye"), Ingredient.of(Material.SHULKER_BOX), Ingredient.of(Material.ECHO_SHARD), Material.BLACK_SHULKER_BOX),
            RecipeSpec.Brewing(key("brew"), Ingredient.of(Material.POTION), Ingredient.of(Material.ECHO_SHARD), item(Material.EXPERIENCE_BOTTLE)),
        )
        results.verdict("every-type-registers") {
            recipes.register(*specs.toTypedArray(), scope = scope)
            val found = mapOf(
                "blast" to (server.getRecipe(key("blast")) as? BlastingRecipe)?.cookingTime,
                "cut" to (server.getRecipe(key("cut")) is StonecuttingRecipe),
                "upgrade" to (server.getRecipe(key("upgrade")) is SmithingTransformRecipe),
                "trim" to (server.getRecipe(key("trim")) is SmithingTrimRecipe),
                "dye" to (server.getRecipe(key("dye")) is TransmuteRecipe),
            )
            (found == mapOf("blast" to 100, "cut" to true, "upgrade" to true, "trim" to true, "dye" to true)) to "found $found"
        }
        results.verdict("shaped-crafts") {
            val made = craft(null, ItemStack.of(Material.ECHO_SHARD), null, null, ItemStack.of(Material.ECHO_SHARD), null, null, ItemStack.of(Material.STICK), null)
            val name = made.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize)
            (made.type == Material.DIAMOND_SWORD && name == "Sculk Blade") to "made ${made.type} named $name"
        }
        results.verdict("shapeless-crafts") {
            val made = craft(ItemStack.of(Material.ECHO_SHARD), ItemStack.of(Material.FLINT))
            (made.type == Material.GRAVEL && made.amount == 4) to "made ${made.amount} ${made.type}"
        }
        results.verdict("tag-ingredient-takes-any-member") {
            val oak = craft(ItemStack.of(Material.OAK_PLANKS), ItemStack.of(Material.ECHO_SHARD)).type
            val birch = craft(ItemStack.of(Material.BIRCH_PLANKS), ItemStack.of(Material.ECHO_SHARD)).type
            (oak == Material.BARREL && birch == Material.BARREL) to "oak made $oak, birch made $birch"
        }
        results.verdict("exact-ingredient-takes-only-that-item") {
            val withToken = craft(token.create(), ItemStack.of(Material.ECHO_SHARD)).type
            val withPaper = craft(ItemStack.of(Material.PAPER), ItemStack.of(Material.ECHO_SHARD)).type
            (withToken == Material.EMERALD && withPaper != Material.EMERALD) to "token made $withToken, plain paper made $withPaper"
        }
        results.verdict("taken-keys-are-refused-and-nothing-stays") {
            val other = ResourceScope.root("duplicate")
            val refused = runCatching {
                val fresh = RecipeSpec.Stonecutting(key("fresh"), Ingredient.of(Material.FLINT), item(Material.GRAVEL))
                recipes.register(fresh, specs.first(), scope = other)
            }.exceptionOrNull()
            other.close()
            (refused is IllegalArgumentException && server.getRecipe(key("fresh")) == null) to "refused $refused, fresh ${server.getRecipe(key("fresh"))}"
        }
        results.verdict("recipes-survive-a-data-pack-reload") {
            requireReloads()
            server.reloadData()
            val lost = specs.map { it.key }.filter { it != key("brew") && server.getRecipe(it) == null }
            val made = craft(ItemStack.of(Material.ECHO_SHARD), ItemStack.of(Material.FLINT)).type
            (lost.isEmpty() && made == Material.GRAVEL) to "lost $lost, crafting made $made"
        }
        results.verdict("removed-with-scope") {
            scope.close()
            val left = specs.map { it.key }.filter { server.getRecipe(it) != null }
            val crafted = craft(ItemStack.of(Material.ECHO_SHARD), ItemStack.of(Material.FLINT)).type
            (left.isEmpty() && crafted != Material.GRAVEL) to "still registered $left, crafting made $crafted"
        }
        thread(name = "brewing-check") {
            brewing(recipes)
            dataFolder.mkdirs()
            results.write(File(dataFolder, "results.properties"))
            server.globalRegionScheduler.run(this) { server.shutdown() }
        }
    }

    /** Brews in a real brewing stand at spawn, which ticks only while its chunk is loaded. */
    @OptIn(SculkExperimental::class)
    private fun brewing(recipes: Recipes) {
        val scope = ResourceScope.root("brewing-check")
        val at = server.worlds.first().spawnLocation.clone().add(2.0, 0.0, 2.0)
        results.verdict("exact-brewing-ingredients-must-differ-from-what-a-player-can-make") {
            val renamed = item(Material.ECHO_SHARD) { customName = "Sculk Dust" }
            val refused = onGlobal {
                runCatching {
                    recipes.register(RecipeSpec.Brewing(key("forgeable"), Ingredient.of(Material.POTION), Ingredient.exact(renamed), item(Material.GLASS_BOTTLE)), scope = scope)
                }.exceptionOrNull()
            }
            (refused is IllegalArgumentException && server.getRecipe(key("forgeable")) == null) to "refused $refused"
        }
        results.verdict("a-brewing-recipe-brews-in-a-real-stand") {
            onGlobal {
                recipes.register(RecipeSpec.Brewing(key("dust"), Ingredient.of(Material.POTION), Ingredient.exact(dust), item(Material.EXPERIENCE_BOTTLE) { name = "Brewed" }), scope = scope)
            }
            val kind = server.getRecipe(key("dust"))?.javaClass?.simpleName
            val made = brew(at, dust.create())
            (made == Material.EXPERIENCE_BOTTLE) to "made $made with recipe $kind"
        }
        results.verdict("a-brewing-recipe-brews-after-a-data-pack-reload") {
            requireReloads()
            onGlobal(server::reloadData)
            val made = brew(at, dust.create())
            (made == Material.EXPERIENCE_BOTTLE) to "made $made, recipe ${server.getRecipe(key("dust"))}"
        }
        results.verdict("a-renamed-vanilla-item-does-not-brew") {
            val renamed = ItemStack.of(Material.ECHO_SHARD).apply { editMeta { it.customName(Component.text("Sculk Dust")) } }
            val made = brew(at, renamed, seconds = 8)
            (made == Material.POTION) to "made $made"
        }
        onGlobal { scope.close() }
        results.verdict("brewing-recipes-are-removed-with-scope") {
            val made = brew(at, dust.create(), seconds = 8)
            (made == Material.POTION && server.getRecipe(key("dust")) == null) to "made $made, recipe ${server.getRecipe(key("dust"))}"
        }
    }

    private fun requireReloads() {
        if (sculk.platform.kind.isRegionized) throw SkipScenario("Folia and Canvas cannot reload data packs")
    }

    /** What the first bottle slot holds after brewing [ingredient] onto a potion with fuel for up to [seconds]. */
    private fun brew(at: Location, ingredient: ItemStack, seconds: Int = 40): Material {
        onRegion(at) {
            at.world.addPluginChunkTicket(at.blockX shr 4, at.blockZ shr 4, this)
            at.block.type = Material.AIR
            at.block.type = Material.BREWING_STAND
            val inventory = (at.block.state as BrewingStand).inventory
            inventory.fuel = ItemStack.of(Material.BLAZE_POWDER)
            inventory.ingredient = ingredient
            inventory.setItem(0, ItemStack.of(Material.POTION))
        }
        val brewed = awaitValue(seconds.seconds, 250.milliseconds) {
            onRegion(at) { (at.block.state as BrewingStand).inventory.getItem(0)?.type }?.takeIf { it != Material.POTION }
        }
        return brewed ?: onRegion(at) { (at.block.state as BrewingStand).inventory.getItem(0)?.type ?: Material.AIR }
    }

    private fun <T> onGlobal(action: () -> T): T {
        val result = CompletableFuture<T>()
        server.globalRegionScheduler.run(this) { runCatching(action).fold(result::complete, result::completeExceptionally) }
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun <T> onRegion(location: Location, action: () -> T): T {
        val result = CompletableFuture<T>()
        server.regionScheduler.run(this, location) { runCatching(action).fold(result::complete, result::completeExceptionally) }
        return result.get(10, TimeUnit.SECONDS)
    }

    /** The result of crafting [slots] in a 3x3 grid, filled row by row; empty when nothing matches. */
    private fun craft(vararg slots: ItemStack?): ItemStack {
        val grid = Array(9) { ItemStack.empty() }
        slots.forEachIndexed { index, stack -> if (stack != null) grid[index] = stack }
        return server.craftItemResult(grid, server.worlds.first()).result
    }
}
