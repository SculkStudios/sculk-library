@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import io.papermc.paper.scoreboard.numbers.NumberFormat
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Scoreboard
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.paper.OwnerTasks
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The nametags and below-name lines of every HUD of one `Huds`: one team and one score per player,
 * on the main board and copied onto each board Sculk gave a player for a sidebar, so the cost grows
 * with the player count, not its square. Text is the target's, the same for every viewer.
 */
internal class NameBoards(private val tasks: OwnerTasks) {
    // Touched only inside writes: the main thread on Paper, the global tick on Canvas.
    private val nametags = HashMap<String, Shown.Nametag>()
    private val belowNames = HashMap<String, Component>()
    private val boards: MutableSet<Scoreboard> = Collections.newSetFromMap(IdentityHashMap())

    /** Shows or removes [entry]'s nametag; false while another plugin has them in a team on the main board. */
    fun nametag(entry: String, shown: Shown.Nametag?): Boolean {
        if (shown != null && foreignTeam(entry)) return false
        writes {
            when {
                shown == null -> if (nametags.remove(entry) != null) everyBoard { it.getTeam(TEAM + entry)?.unregister() }

                // Re-checked here: another plugin may have taken the player between the check and this write.
                foreignTeam(entry) -> {}

                else -> {
                    nametags[entry] = shown
                    everyBoard { writeTeam(it, entry, shown) }
                }
            }
        }
        return true
    }

    /** Shows or removes [entry]'s below-name line; false while another plugin's objective holds that slot. */
    fun belowName(entry: String, text: Component?): Boolean {
        if (text != null && foreignBelowName()) return false
        writes {
            when {
                text == null -> if (belowNames.remove(entry) != null) everyBoard { removeScore(it, entry) }

                foreignBelowName() -> {}

                else -> {
                    belowNames[entry] = text
                    everyBoard { writeScore(it, entry, text) }
                }
            }
        }
        return true
    }

    fun forget(entry: String) {
        nametag(entry, null)
        belowName(entry, null)
    }

    /**
     * Removes from the main board the teams and below-name scores a previous run left for players who
     * are not online, which the server saved with the board. A live HUD's player is always online, so
     * another `Huds` loses nothing.
     */
    fun sweep() {
        tasks.onGlobal {
            val main = Bukkit.getScoreboardManager().mainScoreboard
            for (team in main.teams.toList()) {
                if (team.name.startsWith(TEAM) && Bukkit.getPlayerExact(team.name.removePrefix(TEAM)) == null) team.unregister()
            }
            val objective = main.getObjective(OBJECTIVE) ?: return@onGlobal
            for (entry in main.entries.toList()) {
                val score = objective.getScore(entry)
                if (score.isScoreSet && Bukkit.getPlayerExact(entry) == null) score.resetScore()
            }
            if (main.entries.none { objective.getScore(it).isScoreSet }) objective.unregister()
        }
    }

    /** Copies everything onto [board], a board Sculk just made; called inside writes. */
    fun adopt(board: Scoreboard) {
        boards += board
        nametags.forEach { (entry, shown) -> writeTeam(board, entry, shown) }
        belowNames.forEach { (entry, text) -> writeScore(board, entry, text) }
    }

    fun drop(board: Scoreboard) {
        writes { boards -= board }
    }

    private fun everyBoard(action: (Scoreboard) -> Unit) {
        action(Bukkit.getScoreboardManager().mainScoreboard)
        boards.forEach(action)
    }

    private fun foreignTeam(entry: String): Boolean =
        Bukkit.getScoreboardManager().mainScoreboard.getEntryTeam(entry)?.let { it.name != TEAM + entry } ?: false

    private fun foreignBelowName(): Boolean =
        Bukkit.getScoreboardManager().mainScoreboard.getObjective(DisplaySlot.BELOW_NAME)?.let { it.name != OBJECTIVE } ?: false

    private fun writeTeam(board: Scoreboard, entry: String, shown: Shown.Nametag) {
        val team = board.getTeam(TEAM + entry) ?: board.registerNewTeam(TEAM + entry)
        if (team.prefix() != shown.prefix) team.prefix(shown.prefix)
        if (team.suffix() != shown.suffix) team.suffix(shown.suffix)
        if (!team.hasEntry(entry)) team.addEntry(entry)
    }

    // The client draws a below-name score as its number format followed by the objective's name, so
    // a fixed format per player and an empty name show exactly the rendered text.
    private fun writeScore(board: Scoreboard, entry: String, text: Component) {
        val objective = board.getObjective(OBJECTIVE)
            ?: board.registerNewObjective(OBJECTIVE, Criteria.DUMMY, Component.empty()).also { it.setDisplaySlot(DisplaySlot.BELOW_NAME) }
        val score = objective.getScore(entry)
        val format = NumberFormat.fixed(text)
        if (!score.isScoreSet) score.score = 0
        if (score.numberFormat() != format) score.numberFormat(format)
    }

    private fun removeScore(board: Scoreboard, entry: String) {
        val objective = board.getObjective(OBJECTIVE) ?: return
        if (belowNames.isEmpty()) objective.unregister() else objective.getScore(entry).resetScore()
    }

    private fun writes(action: () -> Unit) {
        if (REGIONIZED) tasks.onGlobal(action = action) else action()
    }

    private companion object {
        const val TEAM = "sculk_name_"
        const val OBJECTIVE = "sculk_below"
    }
}
