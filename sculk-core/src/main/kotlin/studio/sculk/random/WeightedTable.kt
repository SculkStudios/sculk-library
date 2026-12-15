package studio.sculk.random

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import kotlin.random.Random

/**
 * One of several items, drawn by relative weight: a prize wheel, a crate, a gacha banner. An item of
 * weight 3 comes up three times as often as one of weight 1, and [odds] are exactly the chances [pick]
 * draws with, so the odds a menu shows are the odds players get.
 *
 * Built from [entries] in order, each item once with a positive weight; an empty table, a duplicate
 * item, or a weight of zero or less throws [IllegalArgumentException]. For weights from a config file
 * or a player, use [of], which answers those as a [SculkFailure.InvalidInput] instead. A config section
 * of item names to weights is already the `Map` the second constructor takes. Immutable and
 * thread-safe; a pick costs O(log n).
 */
@SculkExperimental
public class WeightedTable<T>(entries: List<Pair<T, Int>>) {
    /** A table of [weights], in the map's iteration order. */
    public constructor(weights: Map<T, Int>) : this(weights.toList())

    /** The items and their weights, in the order given. */
    public val entries: List<Pair<T, Int>> = entries.toList()

    /** The sum of every weight. */
    public val totalWeight: Long

    private val items: List<T> = this.entries.map { it.first }

    // Running totals: item i covers the draws from bounds[i - 1] up to, not including, bounds[i].
    private val bounds: LongArray

    init {
        problemOf(this.entries)?.let { throw IllegalArgumentException(it.sentence) }
        var total = 0L
        bounds = LongArray(this.entries.size) { index ->
            total += this.entries[index].second
            total
        }
        totalWeight = total
    }

    // The table a forced pity pick draws from, kept for the last rule seen: a gacha asks with one rule every time.
    @Volatile
    private var pityTable: Pair<Set<T>, WeightedTable<T>>? = null

    /** The number of items. */
    public val size: Int get() = items.size

    /** Each item's chance of being picked, in entry order; the chances sum to 1. */
    public fun odds(): Map<T, Double> = entries.associate { (item, weight) -> item to weight.toDouble() / totalWeight }

    /** One item, drawn by weight with [random]. */
    public fun pick(random: Random = Random.Default): T {
        val draw = random.nextLong(totalWeight)
        var low = 0
        var high = bounds.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            if (bounds[middle] > draw) high = middle else low = middle + 1
        }
        return items[low]
    }

    /** [count] independent picks, so an item may come up more than once. */
    public fun pick(count: Int, random: Random = Random.Default): List<T> {
        require(count >= 0) { "A count is zero or more, not $count." }
        return List(count) { pick(random) }
    }

    /**
     * [count] different items, each drawn by weight from those not yet drawn: the first pick has the
     * chances of [odds], and each later one those of the table without the items already drawn. Throws
     * [IllegalArgumentException] when [count] exceeds [size].
     */
    public fun pickDistinct(count: Int, random: Random = Random.Default): List<T> {
        require(count in 0..size) { "A table of $size items gives 0 to $size different items, not $count." }
        val left = entries.toMutableList()
        var leftWeight = totalWeight
        return List(count) {
            var draw = random.nextLong(leftWeight)
            var index = 0
            while (draw >= left[index].second) draw -= left[index++].second
            val (item, weight) = left.removeAt(index)
            leftWeight -= weight
            item
        }
    }

    /** The table of the items [predicate] keeps, with their weights; throws [IllegalArgumentException] when it keeps none. */
    public fun filter(predicate: (T) -> Boolean): WeightedTable<T> = WeightedTable(entries.filter { predicate(it.first) })

    /**
     * One item, with [rule]'s guarantee: when the [PityRule.within]th pick in a row would come without
     * any of [PityRule.guaranteed], it is drawn from those items alone, by their own weights. Every other
     * pick has the chances of [odds]; the guaranteed draw has those of
     * `filter { it in rule.guaranteed }.odds()`.
     *
     * [sincePity] is how many picks in a row have missed the guaranteed items, as the caller stores it
     * per player; the result carries the count to store next, zero after a guaranteed item, whether
     * drawn by luck or forced. A count at or past the threshold, as after lowering it in a config,
     * forces the next pick. Throws [IllegalArgumentException] for a negative [sincePity] or a rule naming
     * an item the table lacks.
     */
    public fun pickWithPity(rule: PityRule<T>, sincePity: Int, random: Random = Random.Default): PityPick<T> {
        require(sincePity >= 0) { "A pity count is zero or more, not $sincePity." }
        val guaranteed = guaranteedTable(rule.guaranteed)
        if (sincePity + 1 >= rule.within) return PityPick(guaranteed.pick(random), sincePity = 0, forced = true)
        val item = pick(random)
        return PityPick(item, sincePity = if (item in rule.guaranteed) 0 else sincePity + 1, forced = false)
    }

    /** `filter { it in guaranteed }`, built once per rule and checked to name only items of this table. */
    private fun guaranteedTable(guaranteed: Set<T>): WeightedTable<T> {
        pityTable?.let { (kept, table) -> if (kept == guaranteed) return table }
        val missing = guaranteed.filterNot { it in items }
        require(missing.isEmpty()) { "The pity rule names items the table lacks: $missing." }
        return filter { it in guaranteed }.also { pityTable = guaranteed to it }
    }

    override fun toString(): String = "WeightedTable(${entries.joinToString { (item, weight) -> "$item=$weight" }})"

    private class Problem(val expected: String, val received: String, val sentence: String)

    @SculkExperimental
    public companion object {
        /**
         * A table of [entries] read from a config file or a player: an empty list, a duplicate item or a
         * weight of zero or less is a [SculkFailure.InvalidInput] at [location], such as the file and key
         * it came from, never an exception.
         */
        public fun <T> of(entries: List<Pair<T, Int>>, location: String = "weighted table"): SculkResult<WeightedTable<T>> {
            val problem = problemOf(entries) ?: return SculkResult.success(WeightedTable(entries))
            return SculkFailure.InvalidInput(location, problem.expected, problem.received)
        }

        /** A table of [weights], in the map's iteration order, as the list overload reads them. */
        public fun <T> of(weights: Map<T, Int>, location: String = "weighted table"): SculkResult<WeightedTable<T>> =
            of(weights.toList(), location)

        /** The first reason [entries] cannot be a table, or null when they can. */
        private fun <T> problemOf(entries: List<Pair<T, Int>>): Problem? {
            if (entries.isEmpty()) return Problem("at least one entry", "none", "A weighted table has at least one entry.")
            val seen = HashSet<T>()
            for ((item, weight) in entries) {
                if (weight <= 0) {
                    return Problem("a positive weight for every item", "$item=$weight", "Every weight is positive; $item has $weight.")
                }
                if (!seen.add(item)) return Problem("each item once", "$item twice", "$item is in the table twice.")
            }
            return null
        }
    }
}

/**
 * At least one of [guaranteed] within every [within] picks: a gacha's pity. Throws
 * [IllegalArgumentException] for an empty set or a threshold below 1; a threshold of 1 guarantees
 * every pick.
 */
@SculkExperimental
public class PityRule<T>(guaranteed: Set<T>, public val within: Int) {
    /** The items the rule guarantees. */
    public val guaranteed: Set<T> = guaranteed.toSet()

    init {
        require(this.guaranteed.isNotEmpty()) { "A pity rule guarantees at least one item." }
        require(within >= 1) { "A pity rule guarantees within at least one pick, not $within." }
    }

    override fun toString(): String = "PityRule(one of $guaranteed within $within)"
}

/** The [item] a [WeightedTable.pickWithPity] drew, the [sincePity] count to store, and whether the rule [forced] it. */
@SculkExperimental
public data class PityPick<T>(public val item: T, public val sincePity: Int, public val forced: Boolean)
