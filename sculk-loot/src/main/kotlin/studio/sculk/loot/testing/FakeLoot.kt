package studio.sculk.loot.testing

import net.kyori.adventure.key.Key
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.loot.Loot
import studio.sculk.loot.LootMode
import studio.sculk.loot.LootRoll
import studio.sculk.loot.LootRule
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * A [Loot] for tests, without a server: [roll] applies the live rules as `PaperLoot` does, to loot
 * given as specs, with [random] deciding chances and amounts (seed it for repeatable tests).
 */
@SculkExperimental
public class FakeLoot(
    private val random: Random = Random(0),
    override val scope: ResourceScope = ResourceScope.root("fake-loot"),
) : Loot {
    private val rules = CopyOnWriteArrayList<LootRule>()

    /** The rules currently applied, in order. */
    public val active: List<LootRule> get() = rules.toList()

    override fun register(rule: LootRule, scope: ResourceScope): SculkHandle {
        rules += rule
        val removal = SculkHandle.once { rules.remove(rule) }
        val owned = scope.onClose(removal::close)
        return SculkHandle.once {
            owned.close()
            removal.close()
        }
    }

    /** What a roll of [table] that generated [loot] ends with once every rule ran. */
    public fun roll(
        table: Key,
        loot: List<ItemSpec> = emptyList(),
        luck: Float = 0f,
        looter: UUID? = null,
        killer: UUID? = null,
        fromPlugin: Boolean = false,
    ): List<ItemSpec> {
        val roll = LootRoll(table, looter, killer, luck, fromPlugin)
        val result = loot.toMutableList()
        rules.forEach { rule ->
            val picked = rule.pick(roll, random) ?: return@forEach
            if (rule.mode == LootMode.REPLACE) result.clear()
            result += picked
        }
        return result
    }
}
