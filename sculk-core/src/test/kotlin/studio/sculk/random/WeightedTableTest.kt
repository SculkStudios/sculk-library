package studio.sculk.random

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import kotlin.random.Random

@OptIn(SculkExperimental::class)
class WeightedTableTest {
    private val wheel = WeightedTable(listOf("coal" to 1, "iron" to 2, "gold" to 3, "diamond" to 4))

    /** Draws the lowest value every time, so a pick always lands in the first entry left. */
    private val lowest = object : Random() {
        override fun nextBits(bitCount: Int): Int = 0
    }

    @Test
    fun `odds are each weight over the total, in entry order, and sum to one`() {
        val odds = wheel.odds()
        assertEquals(listOf("coal", "iron", "gold", "diamond"), odds.keys.toList())
        assertEquals(listOf(0.1, 0.2, 0.3, 0.4), odds.values.toList())
        assertEquals(1.0, odds.values.sum(), 1e-12)
        assertEquals(10L, wheel.totalWeight)
    }

    @Test
    fun `a table built from a config map keeps the map's order and weights`() {
        val table = WeightedTable(linkedMapOf("key" to 5, "nothing" to 15))
        assertEquals(mapOf("key" to 0.25, "nothing" to 0.75), table.odds())
        assertEquals(listOf("key" to 5, "nothing" to 15), table.entries)
    }

    @Test
    fun `seeded picks follow the published odds within a chi-square bound`() {
        val draws = 100_000
        val counts = wheel.pick(draws, Random(20261214)).groupingBy { it }.eachCount()
        val chiSquare = wheel.odds().entries.sumOf { (item, chance) ->
            val expected = draws * chance
            val observed = counts[item] ?: 0
            (observed - expected) * (observed - expected) / expected
        }
        // 16.27 is the 0.1 % critical value for three degrees of freedom; the seed makes the draw the same every run.
        assertTrue(chiSquare < 16.27, "chi-square $chiSquare over $counts")
    }

    @Test
    fun `a pick lands on the item whose weight covers the draw`() {
        assertEquals("coal", wheel.pick(lowest))
        val highest = object : Random() {
            override fun nextBits(bitCount: Int): Int = -1

            override fun nextLong(from: Long, until: Long): Long = until - 1
        }
        assertEquals("diamond", wheel.pick(highest))
    }

    @Test
    fun `distinct picks never repeat an item and can take the whole table`() {
        val all = wheel.pickDistinct(4, Random(7))
        assertEquals(wheel.entries.map { it.first }.toSet(), all.toSet())
        assertEquals(listOf("coal", "iron"), wheel.pickDistinct(2, lowest))
        assertEquals(emptyList<String>(), wheel.pickDistinct(0))
        assertThrows(IllegalArgumentException::class.java) { wheel.pickDistinct(5) }
    }

    @Test
    fun `seeded distinct first picks follow the published odds`() {
        val draws = 50_000
        val random = Random(42)
        val counts = List(draws) { wheel.pickDistinct(2, random).first() }.groupingBy { it }.eachCount()
        val chiSquare = wheel.odds().entries.sumOf { (item, chance) ->
            val expected = draws * chance
            val observed = counts[item] ?: 0
            (observed - expected) * (observed - expected) / expected
        }
        assertTrue(chiSquare < 16.27, "chi-square $chiSquare over $counts")
    }

    @Test
    fun `pity forces a guaranteed item exactly on the nth pick in a row without one and resets the count`() {
        val rule = PityRule(setOf("diamond"), within = 10)
        var since = 0
        repeat(9) { pick ->
            val drawn = wheel.pickWithPity(rule, since, lowest)
            assertEquals(PityPick("coal", pick + 1, forced = false), drawn)
            since = drawn.sincePity
        }
        assertEquals(PityPick("diamond", 0, forced = true), wheel.pickWithPity(rule, since, lowest))
    }

    @Test
    fun `a guaranteed item drawn by luck resets the count without forcing`() {
        val rule = PityRule(setOf("coal"), within = 10)
        assertEquals(PityPick("coal", 0, forced = false), wheel.pickWithPity(rule, sincePity = 4, random = lowest))
    }

    @Test
    fun `a forced pick draws among the guaranteed items by their own weights`() {
        val rule = PityRule(setOf("gold", "diamond"), within = 3)
        assertEquals(PityPick("gold", 0, forced = true), wheel.pickWithPity(rule, sincePity = 2, random = lowest))
        assertEquals(mapOf("gold" to 3.0 / 7, "diamond" to 4.0 / 7), wheel.filter { it in rule.guaranteed }.odds())
    }

    @Test
    fun `a count past the threshold forces the next pick`() {
        val rule = PityRule(setOf("diamond"), within = 5)
        assertTrue(wheel.pickWithPity(rule, sincePity = 40, random = lowest).forced)
    }

    @Test
    fun `a threshold of one guarantees every pick`() {
        val rule = PityRule(setOf("iron"), within = 1)
        repeat(20) { assertEquals("iron", wheel.pickWithPity(rule, 0, Random(it)).item) }
    }

    @Test
    fun `an empty table, a weight of zero or less and a duplicate item are refused`() {
        assertThrows(IllegalArgumentException::class.java) { WeightedTable(emptyList<Pair<String, Int>>()) }
        assertThrows(IllegalArgumentException::class.java) { WeightedTable(listOf("a" to 1, "b" to 0)) }
        assertThrows(IllegalArgumentException::class.java) { WeightedTable(listOf("a" to -3)) }
        assertThrows(IllegalArgumentException::class.java) { WeightedTable(listOf("a" to 1, "a" to 2)) }
        assertThrows(IllegalArgumentException::class.java) { wheel.pick(-1) }
        assertThrows(IllegalArgumentException::class.java) { wheel.filter { false } }
    }

    @Test
    fun `weights from a config file are a result, and a bad one names where it came from instead of throwing`() {
        assertEquals(wheel.entries, WeightedTable.of(wheel.entries).getOrThrow().entries)
        assertEquals(listOf("key" to 5), WeightedTable.of(linkedMapOf("key" to 5)).getOrThrow().entries)

        val result = WeightedTable.of(listOf("a" to 1, "b" to 0), "crates.yml: rewards")
        val zero = assertInstanceOf(SculkFailure.InvalidInput::class.java, result)
        assertEquals("crates.yml: rewards", zero.location)
        assertEquals("b=0", zero.received)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, WeightedTable.of(emptyMap<String, Int>()))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, WeightedTable.of(listOf("a" to 1, "a" to 2)))
    }

    @Test
    fun `a forced pity pick draws exactly as the guaranteed items' own table does, every time`() {
        val rule = PityRule(setOf("iron", "diamond"), within = 3)
        val guaranteed = wheel.filter { it in rule.guaranteed }
        repeat(50) { seed ->
            val forced = wheel.pickWithPity(rule, sincePity = 2, Random(seed))
            assertTrue(forced.forced)
            assertEquals(guaranteed.pick(Random(seed)), forced.item)
        }
        val other = PityRule(setOf("coal"), within = 1)
        assertEquals("coal", wheel.pickWithPity(other, 0, Random(1)).item)
        assertEquals(guaranteed.pick(Random(7)), wheel.pickWithPity(rule, 2, Random(7)).item)
    }

    @Test
    fun `a pity rule without items, below one pick or naming a missing item is refused`() {
        assertThrows(IllegalArgumentException::class.java) { PityRule(emptySet<String>(), within = 10) }
        assertThrows(IllegalArgumentException::class.java) { PityRule(setOf("diamond"), within = 0) }
        assertThrows(IllegalArgumentException::class.java) { wheel.pickWithPity(PityRule(setOf("emerald"), 10), 0) }
        assertThrows(IllegalArgumentException::class.java) { wheel.pickWithPity(PityRule(setOf("diamond"), 10), -1) }
    }

    @Test
    fun `weights summing past an int are drawn without overflow`() {
        val huge = WeightedTable(listOf("a" to Int.MAX_VALUE, "b" to Int.MAX_VALUE))
        assertEquals(2L * Int.MAX_VALUE, huge.totalWeight)
        assertFalse(huge.pick(1_000, Random(3)).toSet().size < 2)
    }
}
