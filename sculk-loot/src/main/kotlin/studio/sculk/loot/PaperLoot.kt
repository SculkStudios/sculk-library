package studio.sculk.loot

import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.world.LootGenerateEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level
import kotlin.random.Random

/**
 * [Loot] on Paper, Folia and Canvas, through `LootGenerateEvent`: the loot a table generates into a
 * container (chests, barrels, chest minecarts and the like), not mob drops, which the game rolls without
 * that event. Rules run in the order they were added, each on what the earlier ones left.
 *
 * The event's own list is never changed: the loot is copied, changed and handed back, and every
 * added item is a new stack from its spec, so no two containers, rolls or rules share a stack.
 * Vanilla rolls a container's table once, on first opening, and clears it, so opening it again adds
 * nothing.
 */
@SculkExperimental
public class PaperLoot(private val plugin: Plugin, private val random: Random = Random.Default) : Loot {
    private val rules = CopyOnWriteArrayList<LootRule>()
    private val listening = AtomicBoolean()

    private val listener = object : Listener {
        @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
        fun onGenerate(event: LootGenerateEvent) {
            if (rules.isEmpty()) return
            val context = event.lootContext
            val roll = LootRoll(
                table = event.lootTable.key,
                looter = event.entity?.uniqueId,
                killer = context.killer?.uniqueId,
                luck = context.luck,
                fromPlugin = event.isPlugin,
            )
            var loot: MutableList<ItemStack>? = null
            for (rule in rules) {
                val picked = try {
                    rule.pick(roll, random)
                } catch (failure: Exception) {
                    plugin.logger.log(Level.SEVERE, "A loot rule failed for $roll", failure)
                    null
                } ?: continue
                val changed = loot ?: ArrayList(event.loot).also { loot = it }
                if (rule.mode == LootMode.REPLACE) changed.clear()
                picked.forEach { changed += it.create() }
            }
            loot?.let(event::setLoot)
        }
    }

    override fun modify(scope: ResourceScope, rule: LootRule): SculkHandle {
        if (listening.compareAndSet(false, true)) plugin.server.pluginManager.registerEvents(listener, plugin)
        rules += rule
        val removal = SculkHandle.once { rules.remove(rule) }
        val owned = scope.onClose(removal::close)
        return SculkHandle.once {
            owned.close()
            removal.close()
        }
    }
}
