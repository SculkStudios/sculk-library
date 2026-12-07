package studio.sculk.itemsadder

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ItemsAdderIdsTest {
    @Test
    fun `an ItemsAdder id keeps its own namespace`() {
        assertEquals(Key.key("iasurvival", "ruby"), ItemsAdderIds.key("iasurvival:ruby"))
        assertEquals("iasurvival:ruby", ItemsAdderIds.id(Key.key("iasurvival:ruby")))
    }

    @Test
    fun `an id without a namespace or that is not a valid key is left out`() {
        assertNull(ItemsAdderIds.key("ruby"))
        assertNull(ItemsAdderIds.key("IASurvival:Ruby"))
    }

    @Test
    fun `a vanilla key is never sent to ItemsAdder`() {
        assertNull(ItemsAdderIds.id(Key.key("minecraft:diamond")))
    }
}
