package studio.sculk.loot

import net.kyori.adventure.key.Key
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import java.util.UUID
import kotlin.random.Random

/**
 * One item a [LootRule] may add to a roll: [item] with probability [chance] plus [luckBonus] for
 * each point of the roll's luck, clamped to 0..1, as vanilla's `random_chance_with_enchanted_bonus`
 * and luck-scaled weights read luck. [amount] is how many, picked evenly; the spec's own amount when null.
 */
@SculkExperimental
public class LootEntry(
    public val item: ItemSpec,
    public val chance: Double = 1.0,
    public val luckBonus: Double = 0.0,
    amount: IntRange? = null,
) {
    public val amount: IntRange = amount ?: item.amount..item.amount

    init {
        require(chance in 0.0..1.0) { "a chance is 0 to 1, was $chance" }
        require(luckBonus.isFinite()) { "a luck bonus is a finite number, was $luckBonus" }
        val most = item.maxStackSize ?: ItemSpec.MAX_STACK
        require(!this.amount.isEmpty() && this.amount.first >= 1 && this.amount.last <= most) {
            "an amount is 1 to $most, was ${this.amount}"
        }
    }

    /** This entry's chance at [luck]. */
    public fun chanceAt(luck: Float): Double = (chance + luckBonus * luck).coerceIn(0.0, 1.0)

    override fun toString(): String = "LootEntry($item, chance=$chance, luckBonus=$luckBonus, amount=$amount)"
}

/** What a loot table is being rolled for. */
@SculkExperimental
public class LootRoll(
    /** The table being rolled, such as `minecraft:chests/simple_dungeon`. */
    public val table: Key,
    /** The player or entity whose action rolls it: who opens the chest, breaks the pot or kills the mob. */
    public val looter: UUID?,
    /** The player credited with a kill, when a kill rolls it. */
    public val killer: UUID?,
    /** The luck the table rolls with: the looter's luck attribute and effects. */
    public val luck: Float,
    /** Whether a plugin rolled the table (`LootTable.fillInventory`) rather than the game. */
    public val fromPlugin: Boolean,
) {
    override fun toString(): String = "LootRoll(${table.asString()}, looter=$looter, killer=$killer, luck=$luck, fromPlugin=$fromPlugin)"
}

/** Whether a rule's entries go beside the table's own loot or instead of it. */
@SculkExperimental
public enum class LootMode {
    /** The entries join what the table rolled. */
    ADD,

    /** The entries are all the roll gives; with none, the roll gives nothing. */
    REPLACE,
}

/**
 * Changes the loot [tables] generate in a container, as [mode] says, when [condition] accepts the
 * roll. Rolls a plugin makes are left alone unless [includePluginRolls] is set, so a plugin that
 * fills its own crates from a table does not also get these entries. The condition runs on the
 * thread that rolls the table (the region owning the container) and must not block.
 */
@SculkExperimental
public class LootRule(
    tables: Set<Key>,
    entries: List<LootEntry>,
    public val mode: LootMode = LootMode.ADD,
    public val includePluginRolls: Boolean = false,
    public val condition: (LootRoll) -> Boolean = { true },
) {
    public val tables: Set<Key> = tables.toSet()
    public val entries: List<LootEntry> = entries.toList()

    init {
        require(tables.isNotEmpty()) { "A loot rule names no tables; pass the keys of the loot tables it changes." }
        require(mode == LootMode.REPLACE || entries.isNotEmpty()) {
            "The ADD loot rule for $tables has no entries; give it at least one, or use LootMode.REPLACE to empty those tables."
        }
    }

    /**
     * The items this rule gives [roll], each a spec with its amount, or null when the rule does not
     * apply to it. Throws whatever [condition] throws.
     */
    public fun pick(roll: LootRoll, random: Random): List<ItemSpec>? {
        if (roll.table !in tables || (roll.fromPlugin && !includePluginRolls) || !condition(roll)) return null
        return entries.mapNotNull { entry ->
            if (random.nextDouble() >= entry.chanceAt(roll.luck)) return@mapNotNull null
            val amount = entry.amount.random(random)
            if (amount == entry.item.amount) entry.item else entry.item.with { this.amount = amount }
        }
    }

    override fun toString(): String = "LootRule($mode ${tables.joinToString { it.asString() }}, ${entries.size} entries)"
}

/**
 * Loot rules that change what loot tables generate, each for as long as its scope or handle lives.
 * [PaperLoot] applies them on a server; `FakeLoot` in the `testing` package rolls them in tests.
 */
@SculkExperimental
public interface Loot {
    /** Where rules belong unless [register] names another scope: the plugin's own. */
    public val scope: ResourceScope

    /** Applies [rule] to every matching roll until the returned handle or [scope] closes. Any thread. */
    public fun register(rule: LootRule, scope: ResourceScope = this.scope): SculkHandle
}
