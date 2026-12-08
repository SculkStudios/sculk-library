@file:OptIn(SculkExperimental::class)

package studio.sculk.registry

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow

/** Name resolution over fixed key sets, as each anchor's registry would hold them, without a server. */
class RegistryNamesTest {
    private fun names(registry: String, vararg keys: String) = RegistryNames.of(Key.key(registry), keys.map { Key.key(it) })

    private val items = names("minecraft:item", "diamond_sword", "diamond", "stone", "stone_bricks", "iron_chain", "nexo:ruby")
    private val sounds = names("minecraft:sound_event", "entity.experience_orb.pickup", "item.lead.tied", "block.note_block.chime")
    private val effects = names("minecraft:mob_effect", "strength", "speed", "slowness", "slow_falling", "instant_health")
    private val attributes = names("minecraft:attribute", "max_health", "movement_speed")
    private val particles = names("minecraft:particle_type", "dust", "smoke", "flame")

    private fun RegistryNames.key(text: String): String = resolve(text).getOrThrow().asString()

    private fun RegistryNames.unknown(text: String): UnknownEntry =
        resolve(text) as? UnknownEntry ?: error("'$text' resolved to ${resolve(text)}")

    @Test
    fun `keys, bare paths, any case, spaces and dashes all name the same entry`() {
        listOf("minecraft:diamond_sword", "diamond_sword", "DIAMOND_SWORD", "Diamond Sword", "diamond-sword", "  minecraft:Diamond Sword ")
            .forEach { assertEquals("minecraft:diamond_sword", items.key(it), it) }
        assertEquals("nexo:ruby", items.key("nexo:ruby"))
        assertEquals("nexo:ruby", items.key("NEXO:RUBY"))
    }

    @Test
    fun `a bukkit sound constant finds the dotted key`() {
        assertEquals("minecraft:entity.experience_orb.pickup", sounds.key("ENTITY_EXPERIENCE_ORB_PICKUP"))
        assertEquals("minecraft:entity.experience_orb.pickup", sounds.key("entity.experience_orb.pickup"))
    }

    @Test
    fun `old bukkit names follow the generated legacy table`() {
        assertEquals("minecraft:strength", effects.key("INCREASE_DAMAGE"))
        assertEquals("minecraft:slowness", effects.key("slow"))
        assertEquals("minecraft:instant_health", effects.key("HEAL"))
        assertEquals("minecraft:max_health", attributes.key("GENERIC_MAX_HEALTH"))
        assertEquals("minecraft:max_health", attributes.key("generic.max_health"))
        assertEquals("minecraft:dust", particles.key("REDSTONE"))
        assertEquals("minecraft:smoke", particles.key("SMOKE_NORMAL"))
    }

    @Test
    fun `a legacy name whose target was renamed reaches the name this version has`() {
        val older = names("minecraft:sound_event", "entity.leash_knot.place")
        assertEquals("minecraft:item.lead.tied", sounds.key("ENTITY_LEASH_KNOT_PLACE"))
        assertEquals("minecraft:entity.leash_knot.place", older.key("ENTITY_LEASH_KNOT_PLACE"))
    }

    @Test
    fun `renamed keys resolve on both sides of the rename`() {
        val older = names("minecraft:item", "chain")
        assertEquals("minecraft:iron_chain", items.key("chain"))
        assertEquals("minecraft:chain", older.key("iron_chain"))
        assertEquals("minecraft:iron_chain", items.key("CHAIN"))
    }

    @Test
    fun `an unknown name suggests the closest entries`() {
        val typo = items.unknown("diamnod_sword")
        assertEquals(listOf(Key.key("minecraft:diamond_sword")), typo.suggestions)
        assertEquals("Did you mean diamond_sword?", typo.hint)
        assertEquals(Key.key("minecraft:diamond"), items.unknown("diam").suggestions.first())
        assertTrue(items.unknown("stoen").suggestions.contains(Key.key("minecraft:stone")))
        assertEquals(emptyList<Key>(), items.unknown("zzzzzzzz").suggestions)
        assertEquals(null, items.unknown("zzzzzzzz").hint)
        assertTrue("minecraft:item" in items.unknown("zzzzzzzz").message)
    }

    @Test
    fun `a removed entry says so instead of guessing`() {
        val removed = names("minecraft:sound_event", "entity.wolf.ambient").unknown("entity.wolf.howl")
        assertTrue("removed" in (removed.hint ?: ""), removed.hint)
    }

    @Test
    fun `a split entry lists every part`() {
        val split = names("minecraft:entity_type", "splash_potion", "lingering_potion").unknown("potion")
        assertEquals(setOf("minecraft:splash_potion", "minecraft:lingering_potion"), split.suggestions.map { it.asString() }.toSet())
    }

    @Test
    fun `tab completion lists keys by prefix, vanilla first`() {
        assertEquals(listOf("minecraft:stone", "minecraft:stone_bricks"), items.suggest("sto").map { it.asString() })
        assertEquals(listOf("nexo:ruby"), items.suggest("nexo:").map { it.asString() })
        assertEquals(1, items.suggest("", limit = 1).size)
        assertEquals(listOf("minecraft:stone_bricks"), items.suggest("Stone B").map { it.asString() })
    }

    @Test
    fun `blank text is unknown, and a negative limit is a programming error`() {
        assertTrue(items.resolve("  ") is UnknownEntry)
        assertThrows<IllegalArgumentException> { items.suggest("a", -1) }
    }

    @Test
    fun `the constant form is how Bukkit writes a name`() {
        assertEquals("ENTITY_EXPERIENCE_ORB_PICKUP", RegistryNames.constant("entity.experience_orb.pickup"))
        assertEquals("DIAMOND_SWORD", RegistryNames.constant(" Diamond--Sword "))
        assertEquals(1, RegistryNames.distance("STOEN", "STONE"))
        assertTrue(items.resolve("minecraft:stone") is SculkResult.Success)
    }

    @Test
    fun `a key another supported version has fails with the versions that have it`() {
        val items = RegistryNames.of(Key.key("minecraft:item"), listOf(Key.key("minecraft:stone")))
        val missing = items.resolve("copper_golem_statue") as UnknownEntry
        assertTrue(missing.reason?.contains("needs Minecraft 1.21.11 and later") == true, missing.describe())
        val item = Key.key("minecraft:item")
        assertEquals("Minecraft 1.21.11 and later", Availability.of(item, Key.key("minecraft:copper_golem_statue"))?.describe())
        assertEquals("Minecraft 1.21.4 only", Availability.of(item, Key.key("minecraft:chain"))?.describe())
        assertEquals(null, Availability.of(item, Key.key("minecraft:stone")))
    }
}
