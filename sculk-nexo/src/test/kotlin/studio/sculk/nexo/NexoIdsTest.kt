package studio.sculk.nexo

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NexoIdsTest {
    @Test
    fun `a Nexo item id becomes a key in the nexo namespace and back`() {
        assertEquals(Key.key("nexo:ruby_sword"), NexoIds.key("ruby_sword"))
        assertEquals("ruby_sword", NexoIds.id(Key.key("nexo:ruby_sword")))
    }

    @Test
    fun `an id that is not a valid key value is left out rather than mangled`() {
        assertNull(NexoIds.key("Ruby Sword"))
        assertNull(NexoIds.key("RubySword"))
    }

    @Test
    fun `a key in another namespace is not a Nexo id`() {
        assertNull(NexoIds.id(Key.key("oraxen:ruby_sword")))
    }
}
