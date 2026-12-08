package studio.sculk.loot

import net.kyori.adventure.key.Key
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.item.item
import studio.sculk.loot.testing.FakeLoot
import java.util.UUID
import kotlin.random.Random

/** Loot rules decide what a roll gets from the roll alone, so they are tested without a server. */
class LootRuleTest {
    private val dungeon = Key.key("minecraft:chests/simple_dungeon")
    private val gem = item(Material.EMERALD) { name = "Sculk Gem" }
    private val bone = item(Material.BONE)

    private fun roll(luck: Float = 0f, fromPlugin: Boolean = false, looter: UUID? = null) =
        LootRoll(dungeon, looter, null, luck, fromPlugin)

    @Test
    fun `a rule applies only to its tables and not to plugin rolls unless asked`() {
        val rule = LootRule(setOf(dungeon), listOf(LootEntry(gem)))
        assertEquals(listOf(gem), rule.pick(roll(), Random(1)))
        assertNull(rule.pick(LootRoll(Key.key("minecraft:chests/igloo_chest"), null, null, 0f, false), Random(1)))
        assertNull(rule.pick(roll(fromPlugin = true), Random(1)))
        val plugins = LootRule(setOf(dungeon), listOf(LootEntry(gem)), includePluginRolls = true)
        assertEquals(listOf(gem), plugins.pick(roll(fromPlugin = true), Random(1)))
    }

    @Test
    fun `luck raises an entry's chance and the chance stays within zero and one`() {
        val entry = LootEntry(gem, chance = 0.1, luckBonus = 0.2)
        assertEquals(0.1, entry.chanceAt(0f), 1e-9)
        assertEquals(0.5, entry.chanceAt(2f), 1e-9)
        assertEquals(1.0, entry.chanceAt(100f), 1e-9)
        assertEquals(0.0, entry.chanceAt(-100f), 1e-9)
        val rule = LootRule(setOf(dungeon), listOf(entry))
        val lucky = (1..200).count { seed -> rule.pick(roll(luck = 5f), Random(seed))?.isNotEmpty() == true }
        val unlucky = (1..200).count { seed -> rule.pick(roll(luck = -5f), Random(seed))?.isNotEmpty() == true }
        assertEquals(200, lucky)
        assertEquals(0, unlucky)
    }

    @Test
    fun `the condition sees the looter and can refuse the roll`() {
        val player = UUID.randomUUID()
        val rule = LootRule(setOf(dungeon), listOf(LootEntry(gem)), condition = { it.looter == player })
        assertEquals(listOf(gem), rule.pick(roll(looter = player), Random(1)))
        assertNull(rule.pick(roll(looter = UUID.randomUUID()), Random(1)))
    }

    @Test
    fun `an amount range gives a stack of an amount within it`() {
        val rule = LootRule(setOf(dungeon), listOf(LootEntry(bone, amount = 2..4)))
        val amounts = (1..100).mapTo(HashSet()) { seed -> rule.pick(roll(), Random(seed))?.single()?.amount }
        assertEquals(setOf(2, 3, 4), amounts)
    }

    @Test
    fun `entries and rules refuse what the game cannot give`() {
        assertThrows<IllegalArgumentException> { LootEntry(gem, chance = 1.5) }
        assertThrows<IllegalArgumentException> { LootEntry(gem, amount = 0..2) }
        assertThrows<IllegalArgumentException> { LootEntry(gem, amount = 1..100) }
        assertThrows<IllegalArgumentException> { LootRule(emptySet(), listOf(LootEntry(gem))) }
        assertThrows<IllegalArgumentException> { LootRule(setOf(dungeon), emptyList()) }
        LootRule(setOf(dungeon), emptyList(), LootMode.REPLACE)
    }

    @Test
    fun `the fake adds and replaces as rules say and forgets a rule when its scope closes`() {
        val loot = FakeLoot(Random(7))
        val scope = ResourceScope.root("loot-test")
        loot.register(LootRule(setOf(dungeon), listOf(LootEntry(gem))), scope)
        assertEquals(listOf(bone, gem), loot.roll(dungeon, listOf(bone)))
        val replacing = loot.register(LootRule(setOf(dungeon), listOf(LootEntry(bone)), LootMode.REPLACE), scope)
        assertEquals(listOf(bone), loot.roll(dungeon, listOf(bone)))
        replacing.close()
        assertEquals(listOf(bone, gem), loot.roll(dungeon, listOf(bone)))
        scope.close()
        assertTrue(loot.active.isEmpty())
        assertEquals(listOf(bone), loot.roll(dungeon, listOf(bone)))
    }
}
