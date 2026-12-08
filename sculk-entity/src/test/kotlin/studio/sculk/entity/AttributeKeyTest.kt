package studio.sculk.entity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.getOrNull

/** Keys are parsed without a server; `integration-tests/entity` resolves every constant on every anchor. */
class AttributeKeyTest {
    @Test
    fun `a bare path is in the minecraft namespace`() {
        assertEquals(AttributeKey.MAX_HEALTH, AttributeKey.of("max_health"))
        assertEquals("minecraft:max_health", AttributeKey.of("MAX_HEALTH").key)
    }

    @Test
    fun `names from before Minecraft 1-21-2 lose their category prefix`() {
        assertEquals(AttributeKey.MAX_HEALTH, AttributeKey.parse("generic.max_health").getOrNull())
        assertEquals(AttributeKey.BLOCK_INTERACTION_RANGE, AttributeKey.parse("minecraft:player.block_interaction_range").getOrNull())
        assertEquals(AttributeKey.SPAWN_REINFORCEMENTS, AttributeKey.parse("zombie.spawn_reinforcements").getOrNull())
        assertEquals(AttributeKey.JUMP_STRENGTH, AttributeKey.parse("horse.jump_strength").getOrNull())
    }

    @Test
    fun `Bukkit's old constants and spaced names read as the attribute they mean`() {
        assertEquals(AttributeKey.MAX_HEALTH, AttributeKey.parse("GENERIC_MAX_HEALTH").getOrNull())
        assertEquals(AttributeKey.BLOCK_INTERACTION_RANGE, AttributeKey.parse("PLAYER_BLOCK_INTERACTION_RANGE").getOrNull())
        assertEquals(AttributeKey.MAX_HEALTH, AttributeKey.parse("Max Health").getOrNull())
    }

    @Test
    fun `another namespace keeps its path as written`() {
        assertEquals("example:generic.power", AttributeKey.of("example:generic.power").key)
    }

    @Test
    fun `text that is not a key is invalid input from configuration and a programming error from code`() {
        val failure = AttributeKey.parse("max health!") as SculkFailure.InvalidInput
        assertEquals("attribute", failure.location)
        assertTrue(AttributeKey.parse("a:b:c") is SculkFailure.InvalidInput)
        assertTrue(AttributeKey.parse("") is SculkFailure.InvalidInput)
        assertThrows<IllegalArgumentException> { AttributeKey.of("not a key!") }
    }

    @Test
    fun `every constant for every version is distinct and leaves out the newer ones`() {
        val keys = AttributeKey.EVERY_VERSION
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(AttributeKey.WAYPOINT_TRANSMIT_RANGE !in keys)
        assertTrue(AttributeKey.WAYPOINT_RECEIVE_RANGE !in keys)
    }
}
