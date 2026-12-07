package studio.sculk.oraxen

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OraxenIdsTest {
    @Test
    fun `a Oraxen item id becomes a key in the oraxen namespace and back`() {
        assertEquals(Key.key("oraxen:ruby_sword"), OraxenIds.key("ruby_sword"))
        assertEquals("ruby_sword", OraxenIds.id(Key.key("oraxen:ruby_sword")))
    }

    @Test
    fun `an id that is not a valid key value is left out rather than mangled`() {
        assertNull(OraxenIds.key("Ruby Sword"))
        assertNull(OraxenIds.key("RubySword"))
    }

    @Test
    fun `a key in another namespace is not an Oraxen id`() {
        assertNull(OraxenIds.id(Key.key("nexo:ruby_sword")))
    }
}
