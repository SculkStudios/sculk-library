package studio.sculk.recipe

import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item

/** An exact ingredient a player could make by renaming, enchanting, wearing or dyeing a plain item is refused. */
@OptIn(SculkExperimental::class)
class ForgeableIngredientTest {
    @Test
    fun `a spec that only renames a plain item is forgeable`() {
        assertTrue(Ingredient.forgeable(item(Material.SUGAR) { customName = "Magic Dust" }))
    }

    @Test
    fun `a spec that only enchants, wears or dyes a plain item is forgeable`() {
        assertTrue(Ingredient.forgeable(item(Material.IRON_SWORD) { enchant(Key.key("minecraft:sharpness"), 2) }))
        assertTrue(Ingredient.forgeable(item(Material.IRON_SWORD) { damage = 3 }))
        assertTrue(Ingredient.forgeable(item(Material.LEATHER_HELMET) { dyedColor = Color.RED }))
        assertTrue(Ingredient.forgeable(item(Material.SUGAR) { amount = 5 }))
    }

    @Test
    fun `a custom item id or persistent data makes a spec unforgeable`() {
        assertFalse(
            Ingredient.forgeable(
                item(Material.SUGAR) {
                    customName = "Magic Dust"
                    id = Key.key("shop:magic_dust")
                },
            ),
        )
    }

    @Test
    fun `a component an anvil cannot set makes a spec unforgeable`() {
        assertFalse(Ingredient.forgeable(item(Material.SUGAR) { name = "Magic Dust" }))
        assertFalse(Ingredient.forgeable(item(Material.SUGAR) { model = Key.key("shop:dust") }))
        assertFalse(Ingredient.forgeable(item(Material.SUGAR) { lore("Glitters") }))
    }
}
