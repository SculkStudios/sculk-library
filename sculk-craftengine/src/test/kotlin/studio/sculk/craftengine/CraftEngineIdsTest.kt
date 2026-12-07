package studio.sculk.craftengine

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CraftEngineIdsTest {
    @Test
    fun `a CraftEngine id keeps its own namespace`() {
        assertEquals(Key.key("default:topaz"), CraftEngineIds.key("default", "topaz"))
    }

    @Test
    fun `an id that is not a valid key is left out rather than mangled`() {
        assertNull(CraftEngineIds.key("Default", "topaz"))
        assertNull(CraftEngineIds.key("default", "Topaz Ore"))
    }

    @Test
    fun `a vanilla key is never sent to CraftEngine`() {
        assertFalse(CraftEngineIds.custom(Key.key("minecraft:diamond")))
        assertTrue(CraftEngineIds.custom(Key.key("default:topaz")))
    }
}
