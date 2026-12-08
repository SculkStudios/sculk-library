package studio.sculk.npc.testing

import org.bukkit.Material
import studio.sculk.annotation.SculkExperimental
import studio.sculk.npc.NpcActions
import studio.sculk.npc.NpcStep
import studio.sculk.npc.NpcTarget
import java.util.UUID

/**
 * Runs [NpcActions] for one pretend player without a server, writing what each step did to [transcript]:
 * `message <template>`, `command <line>`, `console <line>`, `sound <key>`, `transfer <host>:<port>`, and
 * `refused <step>` where a requirement stopped the run. Delays wait for [tick]. The player is called [name], holds
 * [permissions] and carries [items], which a taking requirement spends.
 */
@SculkExperimental
public class FakeNpcActions(
    public val name: String = "Steve",
    permissions: Set<String> = emptySet(),
    items: Map<Material, Int> = emptyMap(),
) {
    private val held = permissions.toSet()
    private val carried = items.toMutableMap()
    private val log = mutableListOf<String>()
    private val waiting = mutableListOf<Pair<Long, () -> Unit>>()
    private var now = 0L

    /** What the runs did, in order. */
    public val transcript: List<String> get() = log.toList()

    /** What the player carries now. */
    public val items: Map<Material, Int> get() = carried.filterValues { it > 0 }

    private val target = object : NpcTarget {
        override val id: UUID = UUID.nameUUIDFromBytes(name.toByteArray())

        override fun perform(step: NpcStep): Boolean {
            when (step) {
                is NpcStep.Message -> log += "message ${step.template}"

                is NpcStep.PlayerCommand -> log += "command ${NpcActions.command(step.line, name) ?: return refuse(step)}"

                is NpcStep.ConsoleCommand -> log += "console ${NpcActions.command(step.line, name) ?: return refuse(step)}"

                is NpcStep.PlaySound -> log += "sound ${step.sound.asString()}"

                is NpcStep.Transfer -> log += "transfer ${step.host}:${step.port}"

                is NpcStep.RequirePermission -> if (step.node !in held) return refuse(step)

                is NpcStep.RequireItem -> {
                    val have = carried[step.material] ?: 0
                    if (have < step.amount) return refuse(step)
                    if (step.take) carried[step.material] = have - step.amount
                }

                is NpcStep.Delay -> error("a delay is scheduled, not performed")
            }
            return true
        }

        private fun refuse(step: NpcStep): Boolean {
            log += "refused $step"
            return false
        }

        override fun later(ticks: Long, next: () -> Unit, ended: () -> Unit): Boolean {
            waiting += (now + ticks) to next
            return true
        }

        override fun failed(step: NpcStep, failure: RuntimeException) {
            log += "failed $step: ${failure.message}"
        }
    }

    /** Clicks an NPC that runs [actions], as the player. */
    public fun click(actions: NpcActions) {
        actions.run(target)
    }

    /** Lets [ticks] pass, running every step a delay was holding back. */
    public fun tick(ticks: Long = 1) {
        require(ticks >= 1) { "tick at least once, not $ticks" }
        val until = now + ticks
        while (true) {
            val due = waiting.filter { it.first <= until }.minByOrNull { it.first } ?: break
            waiting.remove(due)
            now = due.first
            due.second()
        }
        now = until
    }
}
