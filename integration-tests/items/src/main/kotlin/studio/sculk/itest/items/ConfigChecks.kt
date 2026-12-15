package studio.sculk.itest.items

import io.papermc.paper.datacomponent.DataComponentTypes
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import org.bukkit.Bukkit
import org.bukkit.inventory.ItemStack
import studio.sculk.item.Inventories
import studio.sculk.item.ItemConfig
import studio.sculk.item.ItemMatch
import studio.sculk.item.item
import studio.sculk.item.matches
import studio.sculk.item.StatusEffects
import kotlin.time.Duration.Companion.seconds

/**
 * Item specs read from and written to configuration on a real server, where enchantment and
 * attribute names resolve against the live registries, legacy Bukkit names included.
 */
@OptIn(SculkExperimental::class)
internal class ConfigChecks(private val verdict: (String, () -> Pair<Boolean, String>) -> Unit) {
    private val plain = PlainTextComponentSerializer.plainText()

    fun run() {
        verdict("item-config-reads-xitemstack-names") {
            val spec = ItemConfig.read(
                mapOf(
                    "material" to "DIAMOND_SWORD",
                    "name" to "&2Cool &lSword",
                    "enchants" to mapOf("DAMAGE_ALL" to 5, "durability" to 2),
                    "attributes" to listOf(mapOf("AttributeName" to "GENERIC_ATTACK_DAMAGE", "amount" to 9, "slot" to "mainhand")),
                    "flags" to listOf("HIDE_ENCHANTS"),
                ),
            ).getOrThrow().check().getOrThrow()
            val stack = spec.create()
            val name = stack.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize)
            val ok = name == "Cool Sword" &&
                stack.getEnchantmentLevel(Enchantment.SHARPNESS) == 5 &&
                stack.getEnchantmentLevel(Enchantment.UNBREAKING) == 2 &&
                spec.attributes.single().attribute == Key.key("minecraft:attack_damage")
            ok to "name '$name', enchantments ${stack.enchantments}, attributes ${spec.attributes}"
        }
        verdict("item-config-round-trip") {
            val book = ItemConfig.read(mapOf("material" to "enchanted_book", "stored-enchants" to mapOf("mending" to 1))).getOrThrow()
            val written = ItemConfig.write(book).getOrThrow()
            val again = ItemConfig.read(written).getOrThrow()
            val stored = book.create().getData(DataComponentTypes.STORED_ENCHANTMENTS)?.enchantments()?.mapKeys { it.key.key.asString() }
            (again == book && stored == mapOf("minecraft:mending" to 1) && book.type == Material.ENCHANTED_BOOK) to
                "written $written, stored $stored"
        }
        verdict("status-effects-from-text") {
            val effect = StatusEffects.parse("INCREASE_DAMAGE, 10, 2 hidden").getOrThrow()
            val ok = effect.type == Key.key("minecraft:strength") && effect.amplifier == 1 && effect.duration == 10.seconds && !effect.particles
            (ok && StatusEffects.write(effect) == "minecraft:strength 10s 2 hidden") to "effect $effect"
        }
        verdict("inventories-count-take-and-match") {
            val coin = item(Material.GOLD_NUGGET) {
                name = "<gold>Coin"
                id = Key.key("shop:coin")
            }
            val inventory = Bukkit.createInventory(null, 27)
            inventory.addItem(coin.with { amount = 40 }.create(), coin.with { amount = 30 }.create(), ItemStack(Material.GOLD_NUGGET, 5))
            val renamed = coin.create().apply { editMeta { it.displayName(net.kyori.adventure.text.Component.text("Worn coin")) } }
            val counts = listOf(
                Inventories.count(inventory, coin),
                Inventories.count(inventory, coin, ItemMatch.TYPE),
                Inventories.count(inventory, coin, ItemMatch.EXACT),
            )
            val tookTooMany = Inventories.take(inventory, coin, 71)
            val took = Inventories.take(inventory, coin, 50)
            val ok = counts == listOf(70, 75, 70) && !tookTooMany && took && Inventories.count(inventory, coin) == 20 &&
                coin.matches(renamed) && !coin.matches(renamed, ItemMatch.EXACT) && !coin.matches(ItemStack(Material.GOLD_NUGGET))
            ok to "counts $counts, took too many $tookTooMany, took $took, left ${Inventories.count(inventory, coin)}"
        }
        verdict("inventories-try-give-fills-what-fits-and-drops-nothing") {
            val coin = item(Material.GOLD_NUGGET) { id = Key.key("shop:coin") }
            val inventory = Bukkit.createInventory(null, 9)
            repeat(8) { inventory.setItem(it, ItemStack(Material.STONE)) }
            val given = Inventories.tryGive(inventory, coin, 100)
            val none = Inventories.tryGive(inventory, coin, 5)
            val ok = given == 64 && none == 0 && Inventories.count(inventory, coin) == 64
            ok to "given $given, then $none, holding ${Inventories.count(inventory, coin)}"
        }
        verdict("item-config-suggests-names") {
            val typo = ItemConfig.read(mapOf("material" to "stone", "enchants" to mapOf("sharpnes" to 1)))
            val hint = (typo as? SculkFailure)?.hint
            (hint?.contains("sharpness") == true) to "failure $typo"
        }
    }
}
