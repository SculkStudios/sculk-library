package studio.sculk.registry

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** The generated legacy-name table as the resolver reads it. */
class LegacyNamesTest {
    @Test
    fun `the generated legacy table reads, and names the line it cannot read`() {
        val parsed = LegacyNames.parse("# header\nmob_effect INCREASE_DAMAGE -> strength\n")
        assertEquals(Key.key("minecraft:strength"), parsed[Key.key("minecraft:mob_effect")]?.get("INCREASE_DAMAGE"))
        val failure = assertThrows<IllegalArgumentException> { LegacyNames.parse("mob_effect SLOW slowness\n") }
        assertTrue("line 1" in (failure.message ?: ""), failure.message)
    }

    @Test
    fun `the shipped table maps the old names configurations still use`() {
        assertEquals(Key.key("minecraft:strength"), LegacyNames.lookup(Key.key("minecraft:mob_effect"), "INCREASE_DAMAGE"))
        assertEquals(Key.key("minecraft:sharpness"), LegacyNames.lookup(Key.key("minecraft:enchantment"), "DAMAGE_ALL"))
        assertEquals(Key.key("minecraft:max_health"), LegacyNames.lookup(Key.key("minecraft:attribute"), "GENERIC_MAX_HEALTH"))
        assertEquals(Key.key("minecraft:dust"), LegacyNames.lookup(Key.key("minecraft:particle_type"), "REDSTONE"))
        assertEquals(null, LegacyNames.lookup(Key.key("minecraft:item"), "DIAMOND_SWORD"))
    }
}
