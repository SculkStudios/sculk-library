@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import io.papermc.paper.registry.RegistryKey
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.attribute.AttributeModifier
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.inventory.ItemRarity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.InvalidConfig
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.registry.RegistryNames
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class ShopConfig(@Contextual val reward: ItemSpec = item(Material.DIAMOND) { name = "<aqua>Prize" })

/** Item sections read and written without a server: registry names come from fixed key sets. */
class ItemConfigTest {
    private val registries: Map<RegistryKey<*>, RegistryNames> = mapOf<RegistryKey<*>, List<String>>(
        RegistryKey.ENCHANTMENT to listOf("sharpness", "smite", "unbreaking", "mending"),
        RegistryKey.ATTRIBUTE to listOf("attack_damage", "max_health", "movement_speed"),
    ).mapValues { (registry, keys) -> RegistryNames.of(registry.key(), keys.map { Key.key("minecraft", it) }) }

    private val names: (RegistryKey<*>) -> RegistryNames = { registries.getValue(it) }

    private fun read(section: Map<String, Any?>) = ItemConfig.read(section, names)

    private val full = item(Material.DIAMOND_SWORD) {
        amount = 1
        name = "<gradient:#7f5af0:#2cb67d>Sculk Blade"
        customName = "<red>Renamed"
        lore("<muted>Hums when the Warden is near.", "<italic>Whispers")
        enchant(Key.key("minecraft:sharpness"), 5)
        glint = true
        unbreakable = true
        hideVanillaLines = true
        hide(TooltipPart.ENCHANTMENTS, TooltipPart.ATTRIBUTES)
        hide(Key.key("minecraft:trim"))
        model = Key.key("shop:blade")
        customModel =
            CustomModel(floats = listOf(7f), flags = listOf(true), strings = listOf("warden"), colors = listOf(Color.fromRGB(0xff8800)))
        maxDamage = 500
        damage = 10
        rarity = ItemRarity.EPIC
        attribute(Key.key("minecraft:attack_damage"), 8.0, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND)
        attribute(
            Key.key("minecraft:movement_speed"),
            0.1,
            AttributeModifier.Operation.MULTIPLY_SCALAR_1,
            EquipmentSlotGroup.ANY,
            Key.key("shop:speed"),
        )
        tooltipStyle = Key.key("shop:fancy")
        enchantable = 15
        id = Key.key("shop:sculk_blade")
    }

    @Test
    fun `every property the shape covers survives a write and a read`() {
        val written = ItemConfig.write(full).getOrThrow()
        assertEquals(full, read(written).getOrThrow())
        assertEquals(ItemReader.KNOWN.filter { it in written }, written.keys.toList())
    }

    @Test
    fun `smaller specs round-trip too, writing only what they set`() {
        val book = item(Material.ENCHANTED_BOOK) {
            storeEnchantment(Key.key("minecraft:mending"))
            amount = 1
        }
        val leather = item(Material.LEATHER_CHESTPLATE) {
            dyedColor = Color.fromRGB(10, 20, 30)
            hideTooltip = true
        }
        val stack = item(Material.STONE) { amount = 32 }
        listOf(book, leather, stack).forEach { spec ->
            assertEquals(spec, read(ItemConfig.write(spec).getOrThrow()).getOrThrow(), spec.toString())
        }
        assertEquals(mapOf("material" to "stone", "amount" to 32), ItemConfig.write(stack).getOrThrow())
    }

    @Test
    fun `an XItemStack section loads as it is`() {
        val section = mapOf(
            "material" to "DIAMOND_SWORD",
            "name" to "&2Cool &lSword",
            "lore" to "&7First line\n&7Second line",
            "amount" to 1,
            "damage" to 3,
            "unbreakable" to true,
            "glow" to true,
            "custom-model-data" to 1234,
            "enchants" to mapOf("DAMAGE_ALL" to 5, "durability" to 3),
            "flags" to listOf("HIDE_ENCHANTS", "HIDE_ATTRIBUTES"),
            "attributes" to
                listOf(mapOf("AttributeName" to "GENERIC_MAX_HEALTH", "amount" to 4, "operation" to "ADD_NUMBER", "slot" to "HEAD")),
        )
        val spec = read(section).getOrThrow()
        assertEquals(Material.DIAMOND_SWORD, spec.type)
        assertEquals("<dark_green>Cool <bold>Sword</bold></dark_green>", spec.name)
        assertEquals(listOf("<gray>First line</gray>", "<gray>Second line</gray>"), spec.lore)
        assertEquals(mapOf(Key.key("minecraft:sharpness") to 5, Key.key("minecraft:unbreaking") to 3), spec.enchantments)
        assertEquals(true, spec.glint)
        assertEquals(CustomModel(floats = listOf(1234f)), spec.customModel)
        assertEquals(setOf(TooltipPart.ENCHANTMENTS, TooltipPart.ATTRIBUTES), spec.hidden)
        assertEquals(Key.key("minecraft:max_health"), spec.attributes.single().attribute)
        assertEquals(EquipmentSlotGroup.HEAD, spec.attributes.single().slot)
    }

    @Test
    fun `keys match without regard to case, dashes or underscores`() {
        val spec = read(mapOf("Material" to "Iron Ingot", "MAX_STACK_SIZE" to 16, "custom_name" to "x")).getOrThrow()
        assertEquals(Material.IRON_INGOT, spec.type)
        assertEquals(16, spec.maxStackSize)
    }

    @Test
    fun `a misspelt key is an error that names the key it meant`() {
        val failure = read(mapOf("material" to "stone", "enchnats" to mapOf("sharpness" to 1))) as SculkFailure.InvalidInput
        assertEquals("item enchnats", failure.location)
        assertEquals("Did you mean enchants?", failure.hint)
    }

    @Test
    fun `an unknown name suggests the registered one`() {
        val enchant = read(mapOf("material" to "stone", "enchants" to mapOf("sharpnes" to 1))) as SculkFailure.InvalidInput
        assertTrue(enchant.hint?.contains("sharpness") == true, enchant.describe())
        val material = read(mapOf("material" to "diamnod_sword"))
        assertTrue(material.toString().contains("diamond_sword"), material.toString())
        assertTrue(read(emptyMap()) is SculkFailure)
    }

    @Test
    fun `values the spec itself refuses are failures, not exceptions`() {
        val tooMany = read(mapOf("material" to "stone", "amount" to 200)) as SculkFailure.InvalidInput
        assertTrue("amount" in tooMany.received, tooMany.describe())
        assertTrue(read(mapOf("material" to "stone", "color" to "not a colour")) is SculkFailure)
        assertTrue(read(mapOf("material" to "stone", "rarity" to "legendary")) is SculkFailure)
    }

    @Test
    fun `a spec with properties configuration cannot hold is refused when written`() {
        val food = item(Material.APPLE) { glider = true }
        val failure = ItemConfig.write(food) as SculkFailure.InvalidInput
        assertTrue("glider" in failure.received, failure.describe())
    }

    @TempDir
    lateinit var directory: Path

    @Test
    fun `an item is a value in a configuration file, written and read back in its shape`() {
        val file = directory.resolve("shop.yml")
        SculkConfig.load<ShopConfig>(file) { serializers = ItemConfig.serializers }.getOrThrow()
        assertTrue("reward:\n  material: diamond\n  name: <aqua>Prize" in file.readText().replace("\r\n", "\n"), file.readText())
        file.writeText("reward:\n  material: GOLD_INGOT\n  amount: 3\n  lore: '&eShiny'\n")
        val shop = SculkConfig.load<ShopConfig>(file) { serializers = ItemConfig.serializers }.getOrThrow().value
        val expected = item(Material.GOLD_INGOT) {
            amount = 3
            lore("<yellow>Shiny</yellow>")
        }
        assertEquals(expected, shop.reward)
        file.writeText("reward:\n  material: stone\n  amont: 3\n")
        val typo = SculkConfig.load<ShopConfig>(file) { serializers = ItemConfig.serializers }
        assertEquals("reward", (typo as InvalidConfig).path)
        assertTrue("amount" in typo.describe(), typo.describe())
    }

    @Test
    fun `item references read vanilla names as people type them`() {
        assertEquals(ItemRef.of(Key.key("minecraft:diamond_sword")), ItemRef.parse("DIAMOND_SWORD").getOrThrow())
        assertEquals(ItemRef.of(Key.key("minecraft:diamond_sword")), ItemRef.parse("Diamond Sword").getOrThrow())
        assertEquals(ItemRef.of(Key.key("nexo:ruby")), ItemRef.parse("nexo:ruby").getOrThrow())
        assertEquals(ItemRef.of(Key.key("minecraft:not_yet_added")), ItemRef.parse("not_yet_added").getOrThrow())
    }
}
