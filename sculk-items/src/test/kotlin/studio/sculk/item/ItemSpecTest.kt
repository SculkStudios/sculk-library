package studio.sculk.item

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemRarity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.pdc.PdcCodec
import studio.sculk.pdc.PdcKey
import studio.sculk.text.Text
import kotlin.time.Duration.Companion.seconds

/** Specs are data: built, compared and rejected without a server. */
@OptIn(SculkExperimental::class)
class ItemSpecTest {
    private val sharpness = Key.key("minecraft:sharpness")
    private val owner = PdcKey(NamespacedKey("shop", "owner"), PdcCodec.STRING)

    private val blade = item(Material.DIAMOND_SWORD) {
        name = "<primary>Sculk Blade"
        lore("<muted>Hums when the Warden is near.")
        enchant(sharpness, 5)
        hide(TooltipPart.ENCHANTMENTS)
        unbreakable = true
        id = Key.key("shop:sculk_blade")
        data(owner, "Daisy")
    }

    @Test
    fun `two specs built the same way are equal, and a changed copy is not`() {
        val again = item(Material.DIAMOND_SWORD) {
            name = "<primary>Sculk Blade"
            lore("<muted>Hums when the Warden is near.")
            enchant(sharpness, 5)
            hide(TooltipPart.ENCHANTMENTS)
            unbreakable = true
            id = Key.key("shop:sculk_blade")
            data(owner, "Daisy")
        }
        assertEquals(blade, again)
        assertEquals(blade.hashCode(), again.hashCode())
        val sharper = blade.with { enchant(sharpness, 6) }
        assertNotEquals(blade, sharper)
        assertEquals(mapOf(sharpness to 6), sharper.enchantments)
        assertEquals(blade.lore, sharper.lore)
    }

    @Test
    fun `a change to any one field makes a spec unequal, before and after its hash is cached`() {
        val variants = listOf<ItemSpecBuilder.() -> Unit>(
            { type = Material.NETHERITE_SWORD },
            { amount = 1 },
            { name = "<primary>Other" },
            { lore("<muted>More") },
            { enchant(Key.key("minecraft:smite"), 1) },
            { storeEnchantment(Key.key("minecraft:smite"), 1) },
            { glint = false },
            { unbreakable = true },
            { hideTooltip = true },
            { hideVanillaLines = true },
            { hide(TooltipPart.ATTRIBUTES) },
            { model = Key.key("shop:blade") },
            { customModel = CustomModel(floats = listOf(1f)) },
            { maxStackSize = 64 },
            { maxDamage = 100 },
            { damage = 0 },
            { rarity = ItemRarity.EPIC },
            { dyedColor = Color.RED },
            { weapon = Weapon() },
            { blocksAttacks = BlocksAttacks() },
            { attackRange = AttackRange() },
            { swingAnimation = SwingAnimation() },
            { useEffects = UseEffects() },
            { piercingWeapon = PiercingWeapon() },
            { kineticWeapon = KineticWeapon() },
            { minimumAttackCharge = 0.5f },
            { customName = "<primary>Renamed" },
            { consumable = Consumable() },
            { food = Food(4, 2f) },
            { useCooldown = UseCooldown(1.seconds) },
            { useRemainder = item(Material.BOWL) },
            { equippable = Equippable(EquipmentSlot.HEAD) },
            { glider = true },
            { tool = Tool() },
            { attribute(Key.key("minecraft:luck"), 1.0) },
            { deathProtection = DeathProtection() },
            { damageResistant = Key.key("minecraft:is_fire") },
            { repairable = KeySet.of(Key.key("minecraft:diamond")) },
            { enchantable = 10 },
            { profile = Profile(name = "Daisy") },
            { potion = Potion(base = Key.key("minecraft:healing")) },
            { writtenBook = WrittenBook("Rules", "Server", listOf(Component.text("Be kind"))) },
            { writableBook = WritableBook(listOf("draft")) },
            { container(item(Material.STONE)) },
            { bundle(item(Material.STONE)) },
            { chargedProjectiles(item(Material.ARROW)) },
            { tooltipStyle = Key.key("shop:gold") },
            { hide(Key.key("minecraft:potion_contents")) },
            { mapColor = Color.BLUE },
            { splitLines = false },
            { component(FakeComponentType.valued("shop:raw"), "value") },
            { remove(FakeComponentType.valued<String>("shop:raw")) },
            { id = Key.key("shop:other") },
            { data(owner, "Alex") },
            { value("price", 5) },
        ).map { change -> item(Material.DIAMOND_SWORD) { amount = 2 }.with(change) }
        val base = item(Material.DIAMOND_SWORD) { amount = 2 }
        variants.forEach { assertNotEquals(base, it, "$it") }
        (variants + base).forEach { it.hashCode() }
        variants.forEach { assertNotEquals(base, it, "$it with cached hashes") }
        val again = item(Material.DIAMOND_SWORD) { amount = 2 }
        assertEquals(base, again)
        assertEquals(base.hashCode(), again.hashCode())
    }

    @Test
    fun `a spec that cannot exist fails where it is declared`() {
        assertThrows<IllegalArgumentException> { item(Material.STONE) { amount = 0 } }
        assertThrows<IllegalArgumentException> { item(Material.STONE) { amount = 100 } }
        assertThrows<IllegalArgumentException> { item(Material.STONE) { name = " " } }
        assertThrows<IllegalArgumentException> { item(Material.STONE) { enchant(sharpness, 256) } }
        assertThrows<IllegalArgumentException> {
            item(Material.STONE) {
                maxStackSize = 16
                amount = 32
            }
        }
        assertThrows<IllegalArgumentException> {
            item(Material.STONE) {
                maxDamage = 10
                damage = 11
            }
        }
        assertThrows<IllegalArgumentException> {
            item(Material.STONE) {
                maxDamage = 10
                maxStackSize = 16
            }
        }
    }

    @Test
    fun `persistent data set twice under one key keeps the last value`() {
        val spec = item(Material.STONE) {
            data(owner, "Alex")
            data(owner, "Steve")
        }
        assertEquals(1, spec.data.size)
        assertEquals("Steve", spec.data.single().value)
    }

    @Test
    fun `values are part of a spec, survive a copy and must be tag names`() {
        val head = item(Material.PLAYER_HEAD) {
            name = "<primary><player>"
            value("player", "Daisy")
        }
        assertEquals(mapOf("player" to "Daisy"), head.values)
        assertNotEquals(head, head.with { value("player", "Alex") })
        assertEquals(head, head.with { lore("<muted>Online") }.with { lore(emptyList()) })
        assertThrows<IllegalArgumentException> { item(Material.STONE) { value("Not A Tag", 1) } }
    }

    @Test
    fun `a component value keeps its own colour in the templates and is its text in values`() {
        val named = item(Material.PLAYER_HEAD) {
            name = "<item>"
            value("item", Component.text("<b>Blade", NamedTextColor.RED))
        }
        val shown = Text.DEFAULT.render("<item>", named.with { amount = 2 }.valueResolver)
        assertEquals(Component.text("<b>Blade", NamedTextColor.RED), shown.compact())
        assertEquals(mapOf("item" to "<b>Blade"), named.values)
        assertNotEquals(named, named.with { value("item", Component.text("<b>Blade", NamedTextColor.BLUE)) })
        assertNotEquals(named, named.with { value("item", "<b>Blade") })
    }

    @Test
    fun `a spec's own value wins over an outside placeholder of the same name, which still fills the other tags`() {
        val offer = item(Material.PAPER) {
            name = "<site> <owner>"
            value("site", "<red>Local")
        }
        val outside = Text.DEFAULT.placeholders(mapOf("site" to "Shared", "owner" to "Alex"))
        assertEquals(Component.text("<red>Local Alex"), Text.DEFAULT.render("<site> <owner>", offer.withOwnValues(outside)).compact())
        val bare = item(Material.PAPER) { name = "<site> <owner>" }
        assertEquals(Component.text("Shared Alex"), Text.DEFAULT.render("<site> <owner>", bare.withOwnValues(outside)).compact())
    }

    @Test
    fun `a value given as text after a component replaces it`() {
        val spec = item(Material.STONE) {
            value("item", Component.text("Blade", NamedTextColor.RED))
            value("item", "Shield")
        }
        assertEquals(item(Material.STONE) { value("item", "Shield") }, spec)
        assertEquals(Component.text("Shield"), Text.DEFAULT.render("<item>", spec.valueResolver).compact())
    }
}
