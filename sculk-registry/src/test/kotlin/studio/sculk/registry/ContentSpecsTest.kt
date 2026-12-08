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

    @Test
    fun `a mob variant names its own registry and keeps to the models its mob has`() {
        val texture = Key.key("shop:entity/pig/void")
        assertEquals(Key.key("minecraft:pig_variant"), PigVariantSpec(texture, VariantModel.COLD).registry)
        assertEquals("ZOMBIE_NAUTILUS_VARIANT", ZombieNautilusVariantSpec(texture, VariantModel.WARM).event)
        assertEquals(texture, CatVariantSpec(texture).babyTexture)
        assertThrows<IllegalArgumentException> { PigVariantSpec(texture, VariantModel.WARM) }
        assertThrows<IllegalArgumentException> { ChickenVariantSpec(texture, VariantModel.WARM) }
        assertThrows<IllegalArgumentException> { ZombieNautilusVariantSpec(texture, VariantModel.COLD) }
    }

    @Test
    fun `sound variants list their sounds in Paper's order with babies like adults by default`() {
        val names = listOf("ambient", "death", "growl", "hurt", "pant", "whine", "step")
        val (ambient, death, growl, hurt, pant) = names.map { Key.key("minecraft:entity.wolf.$it") }
        val adult =
            WolfSounds(ambient, death, growl, hurt, pant, Key.key("minecraft:entity.wolf.whine"), Key.key("minecraft:entity.wolf.step"))
        val wolf = WolfSoundVariantSpec(adult)
        assertEquals(names, wolf.sets[0].map { it.value().substringAfterLast('.') })
        assertEquals(wolf.sets[0], wolf.sets[1])
        assertEquals(Key.key("minecraft:wolf_sound_variant"), wolf.registry)
        val cow = CowSoundVariantSpec(ambient, hurt, death, ambient)
        assertEquals(1, cow.sets.size)
    }

    @Test
    fun `a timeline keeps every marker inside its period`() {
        val dusk = Key.key("shop:dusk")
        val spec = TimelineSpec(Key.key("shop:season"), periodTicks = 1_000, markers = mapOf(dusk to TimeMarker(999)))
        assertEquals(999, spec.markers.getValue(dusk).ticks)
        assertThrows<IllegalArgumentException> { TimelineSpec(Key.key("shop:season"), 1_000, mapOf(dusk to TimeMarker(1_000))) }
        assertThrows<IllegalArgumentException> { TimelineSpec(Key.key("shop:season"), periodTicks = 0) }
        assertThrows<IllegalArgumentException> { TimeMarker(-1) }
        assertEquals(TimeMarker(5_000), TimelineSpec(Key.key("shop:season"), markers = mapOf(dusk to TimeMarker(5_000))).markers[dusk])
    }
}
