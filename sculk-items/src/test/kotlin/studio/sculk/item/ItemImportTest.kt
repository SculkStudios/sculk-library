@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.inventory.EquipmentSlotGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.registry.RegistryNames

class ItemImportTest {
    private val registries: Map<RegistryKey<*>, RegistryNames> = mapOf<RegistryKey<*>, List<String>>(
        RegistryKey.ENCHANTMENT to listOf("sharpness", "unbreaking", "mending"),
        RegistryKey.ATTRIBUTE to listOf("attack_damage", "max_health"),
    ).mapValues { (registry, keys) -> RegistryNames.of(registry.key(), keys.map { Key.key("minecraft", it) }) }

    private fun import(section: Map<String, Any?>) = ItemImport.read(section) { registries.getValue(it) }

    @Test
    fun `an ItemStack serialize section imports with its JSON text as MiniMessage`() {
        val section = mapOf(
            "v" to 4189,
            "type" to "DIAMOND_SWORD",
            "amount" to 1,
            "meta" to mapOf(
                "==" to "ItemMeta",
                "meta-type" to "UNSPECIFIC",
                "display-name" to """{"text":"Blade","color":"red"}""",
                "lore" to listOf("""{"text":"Sharp","italic":false}"""),
                "enchants" to mapOf("DAMAGE_ALL" to 5),
                "Unbreakable" to true,
                "ItemFlags" to listOf("HIDE_ENCHANTS"),
                "Damage" to 12,
                "color" to mapOf("==" to "Color", "RED" to 10, "GREEN" to 20, "BLUE" to 30),
                "attribute-modifiers" to mapOf(
                    "GENERIC_MAX_HEALTH" to listOf(mapOf("key" to "shop:health", "amount" to 2.0, "operation" to 0, "slot" to "head")),
                ),
                "PublicBukkitValues" to mapOf("shop:owner" to "x"),
                "repair-cost" to 3,
            ),
        )
        val imported = import(section).getOrThrow()
        val spec = imported.spec
        assertEquals(Material.DIAMOND_SWORD, spec.type)
        assertEquals("<red>Blade", spec.customName)
        assertEquals(listOf("<!italic>Sharp"), spec.lore)
        assertEquals(mapOf(Key.key("minecraft:sharpness") to 5), spec.enchantments)
        assertEquals(true, spec.unbreakable)
        assertEquals(setOf(TooltipPart.ENCHANTMENTS), spec.hidden)
        assertEquals(12, spec.damage)
        assertEquals(Color.fromRGB(10, 20, 30), spec.dyedColor)
        val attribute = spec.attributes.single()
        assertEquals(Key.key("minecraft:max_health"), attribute.attribute)
        assertEquals(EquipmentSlotGroup.HEAD, attribute.slot)
        assertEquals(Key.key("shop:health"), attribute.id)
        assertEquals(listOf("meta.PublicBukkitValues (no Sculk form)", "meta.repair-cost (no Sculk form)"), imported.dropped)
    }

    @Test
    fun `an XItemStack section keeps what Sculk can carry and names the rest`() {
        val section = mapOf(
            "material" to "POTION",
            "name" to "&cHealing",
            "enchants" to mapOf("DURABILITY" to 1, "NOT_AN_ENCHANT" to 2),
            "rarity" to "mythic",
            "base-effect" to "INSTANT_HEAL,true,false",
            "firework" to mapOf("power" to 1),
        )
        val imported = import(section).getOrThrow()
        assertEquals("<red>Healing</red>", imported.spec.name)
        assertEquals(mapOf(Key.key("minecraft:unbreaking") to 1), imported.spec.enchantments)
        assertEquals(4, imported.dropped.size, imported.dropped.toString())
        assertTrue(imported.dropped.any { it.startsWith("enchants.NOT_AN_ENCHANT") }, imported.dropped.toString())
        assertTrue(imported.dropped.any { it.startsWith("rarity") }, imported.dropped.toString())
        assertTrue("base-effect" in imported.dropped && "firework" in imported.dropped, imported.dropped.toString())
    }

    @Test
    fun `without a material nothing can be imported`() {
        assertTrue(import(mapOf("name" to "x")) is SculkFailure)
        assertTrue(import(mapOf("type" to "NOT_A_THING", "meta" to emptyMap<String, Any>())) is SculkFailure)
    }
}
