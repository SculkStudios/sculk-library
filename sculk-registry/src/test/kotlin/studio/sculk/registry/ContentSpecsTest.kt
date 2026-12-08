package studio.sculk.registry

import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.tag.TagKey
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.inventory.EquipmentSlotGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental

/** Registry content is checked where it is declared, before a bootstrap could fail on it. */
@OptIn(SculkExperimental::class)
class ContentSpecsTest {
    private val swords = EntryKeys.tag(Key.key("minecraft:swords"))
    private val name = Component.text("Lifesteal")

    @Test
    fun `an enchantment keeps Minecraft's level, weight and slot limits`() {
        val spec = EnchantmentSpec(name, swords, setOf(EquipmentSlotGroup.MAINHAND), maxLevel = 3)
        assertEquals(3, spec.maxLevel)
        assertThrows<IllegalArgumentException> { EnchantmentSpec(name, swords, setOf(EquipmentSlotGroup.MAINHAND), maxLevel = 0) }
        assertThrows<IllegalArgumentException> { EnchantmentSpec(name, swords, setOf(EquipmentSlotGroup.MAINHAND), maxLevel = 256) }
        assertThrows<IllegalArgumentException> { EnchantmentSpec(name, swords, setOf(EquipmentSlotGroup.MAINHAND), weight = 1025) }
        assertThrows<IllegalArgumentException> { EnchantmentSpec(name, swords, emptySet()) }
        assertThrows<IllegalArgumentException> { EnchantmentCost(-1, 0) }
    }

    @Test
    fun `entry keys are a tag or at least one entry`() {
        assertEquals("#minecraft:swords", swords.toString())
        assertEquals(EntryKeys.of(Key.key("minecraft:stone")), EntryKeys.of(Key.key("minecraft:stone")))
        assertThrows<IllegalArgumentException> { EntryKeys.of() }
    }

    @Test
    fun `a damage type's message id is a translation key part`() {
        assertEquals("shop.bleed", DamageTypeSpec("shop.bleed").messageId)
        assertThrows<IllegalArgumentException> { DamageTypeSpec("Shop Bleed") }
        assertThrows<IllegalArgumentException> { DamageTypeSpec("bleed", exhaustion = -1f) }
    }

    @Test
    fun `songs, instruments and paintings refuse values the game cannot use`() {
        val sound = SoundEventRef.custom(Key.key("shop:music.theme"))
        assertThrows<IllegalArgumentException> { JukeboxSongSpec(sound, name, lengthSeconds = 0f) }
        assertThrows<IllegalArgumentException> { JukeboxSongSpec(sound, name, lengthSeconds = 10f, comparatorOutput = 16) }
        assertThrows<IllegalArgumentException> { InstrumentSpec(sound, name, durationSeconds = 7f, range = 0f) }
        assertThrows<IllegalArgumentException> { SoundEventRef.custom(Key.key("shop:x"), fixedRange = -1f) }
        assertThrows<IllegalArgumentException> { PaintingVariantSpec(Key.key("shop:sunset"), 17, 1) }
        assertThrows<IllegalArgumentException> { BannerPatternSpec(Key.key("shop:flame"), " ") }
    }

    @Test
    fun `tag changes collect optional entries and included tags per tag`() {
        val changes = TagChanges(RegistryKey.ENCHANTMENT).apply {
            add(Key.key("minecraft:in_enchanting_table"), Key.key("shop:lifesteal"))
            include(Key.key("shop:all"), Key.key("minecraft:in_enchanting_table"))
        }
        val table = TagKey.create(RegistryKey.ENCHANTMENT, Key.key("minecraft:in_enchanting_table"))
        val entry = changes.additions.getValue(table).single()
        assertEquals(TypedKey.create(RegistryKey.ENCHANTMENT, Key.key("shop:lifesteal")).key(), entry.key())
        assertFalse(entry.isTag)
        assertFalse(entry.isRequired)
        val all = changes.additions.getValue(TagKey.create(RegistryKey.ENCHANTMENT, Key.key("shop:all"))).single()
        assertTrue(all.isTag)
        assertThrows<IllegalArgumentException> { TagChanges(RegistryKey.ITEM).add(Key.key("minecraft:swords")) }
    }
}
