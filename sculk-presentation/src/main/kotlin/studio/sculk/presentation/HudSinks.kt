@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import io.papermc.paper.scoreboard.numbers.NumberFormat
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Objective
import org.bukkit.scoreboard.Scoreboard
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.paper.OwnerTasks

/**
 * Draws on a real player. Scoreboard writes go to the global region on Canvas, which requires them
 * there, and run inline on Paper; assigning the player's board stays on the player's thread.
 */
internal class PaperSink(
    private val tasks: OwnerTasks,
    private val player: Player,
    private val names: NameBoards,
    private val lanes: ActionBarLanes? = null,
    private val newSidebar: (Component) -> Pair<Scoreboard, Objective> = { title ->
        val created = Bukkit.getScoreboardManager().newScoreboard
        created to created.registerNewObjective(OBJECTIVE, Criteria.DUMMY, title)
    },
) : HudSink {
    private val bars = HashMap<String, BossBar>()

    // Written on the global tick on Canvas and read on the player's thread.
    @Volatile private var board: Scoreboard? = null

    @Volatile private var objective: Objective? = null

    @Volatile private var previous: Scoreboard? = null

    @Volatile private var creating = false

    @Volatile private var latest: Shown.Sidebar? = null

    // What fill last wrote and into which objective; touched only where scoreboard writes run.
    private var filled: Shown.Sidebar? = null
    private var filledInto: Objective? = null

    // Through the lane, so a message or a warmup holding the bar keeps it until it ends.
    override fun actionBar(text: Component) {
        if (lanes == null) player.sendActionBar(text) else lanes.hud(player, text)
    }

    override fun bar(id: String, shown: Shown.Bar?) {
        val existing = bars[id]
        if (shown == null) {
            existing?.let { player.hideBossBar(it) }
            bars.remove(id)
            return
        }
        if (existing == null) {
            val bar = BossBar.bossBar(shown.title, shown.progress, shown.color, shown.overlay)
            bars[id] = bar
            player.showBossBar(bar)
            return
        }
        if (existing.name() != shown.title) existing.name(shown.title)
        if (existing.progress() != shown.progress) existing.progress(shown.progress)
        if (existing.color() != shown.color) existing.color(shown.color)
        if (existing.overlay() != shown.overlay) existing.overlay(shown.overlay)
    }

    override fun tabList(shown: Shown.TabList?) {
        player.sendPlayerListHeaderAndFooter(shown?.header ?: Component.empty(), shown?.footer ?: Component.empty())
    }

    override fun sidebar(shown: Shown.Sidebar?): Boolean {
        if (shown == null) {
            release()
            return true
        }
        latest = shown
        val main = names.main()
        val current = player.scoreboard
        val ours = board
        // The lease: take the player's board only from the main board, never from another plugin's.
        if (current !== main && current !== ours) {
            release()
            return false
        }
        if (ours == null) {
            if (!creating) create(main)
            return true
        }
        // Created on the global tick but not yet handed to the player, or reset to the main board since.
        if (current === main) onPlayer { if (board === ours && player.scoreboard === main) player.scoreboard = ours }
        writes { objective?.let { made -> latest?.let { fill(made, it) } } }
        return true
    }

    // A scoreboard team is the same for every viewer, so the native path never draws per viewer.
    override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean = names.nametag(player.name, shown)

    override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean = names.belowName(player.name, shown?.text)

    // Canvas requires creating the board, like every scoreboard write, on the global tick.
    private fun create(main: Scoreboard) {
        creating = true
        previous = main
        writes {
            // Cleared even when a write throws, or this HUD would never try to make a sidebar again.
            try {
                val (created, made) = newSidebar(latest?.title ?: Component.empty())
                made.setDisplaySlot(DisplaySlot.SIDEBAR)
                latest?.let { fill(made, it) }
                names.adopt(created)
                objective = made
                board = created
                onPlayer { if (board === created && player.scoreboard === main) player.scoreboard = created }
            } finally {
                creating = false
            }
        }
    }

    private fun fill(objective: Objective, shown: Shown.Sidebar) {
        // Reading a score's name or format back converts it from the server's text each time, so lines unchanged
        // since the last fill of this objective are skipped without asking.
        val before = filled?.takeIf { filledInto === objective }
        filled = shown
        filledInto = objective
        if (before == shown) return
        if (before == null || before.title != shown.title) {
            if (objective.displayName() != shown.title) objective.displayName(shown.title)
        }
        if (before == null || before.numberStyle != shown.numberStyle) {
            val format = shown.numberStyle?.let(NumberFormat::styled) ?: NumberFormat.blank()
            if (objective.numberFormat() != format) objective.numberFormat(format)
        }
        val kept = before?.takeIf { it.lines.size == shown.lines.size }
        for (index in 0 until Surface.Sidebar.MAX_LINES) {
            if (kept != null && kept.lines.getOrNull(index) == shown.lines.getOrNull(index) &&
                kept.numbers.getOrNull(index) == shown.numbers.getOrNull(index)
            ) {
                continue
            }
            val score = objective.getScore(ENTRIES[index])
            val line = shown.lines.getOrNull(index)
            if (line == null) {
                if (score.isScoreSet) score.resetScore()
                continue
            }
            if (!score.isScoreSet || score.score != shown.lines.size - index) score.score = shown.lines.size - index
            if (score.customName() != line) score.customName(line)
            val number = shown.numbers.getOrNull(index)?.let(NumberFormat::fixed)
            if (score.numberFormat() != number) score.numberFormat(number)
        }
    }

    /** Gives back the board the player had, if Sculk's is still the one they see. */
    override fun release() {
        latest = null
        val ours = board ?: return
        val back = previous ?: names.main()
        board = null
        objective = null
        names.drop(ours)
        if (player.isOnline && player.scoreboard === ours) player.scoreboard = back
    }

    private fun writes(action: () -> Unit) {
        if (REGIONIZED) tasks.onGlobal(action = action) else action()
    }

    private fun onPlayer(action: () -> Unit) {
        tasks.onEntity(player, action = action)
    }

    private companion object {
        const val OBJECTIVE = "sculk_hud"
        val ENTRIES = Array(Surface.Sidebar.MAX_LINES) { "sculk_line_$it" }
    }
}

/** Draws the scoreboard surfaces on [board] and the rest natively; the server's scoreboards are never touched. */
internal class BoardSink(private val native: PaperSink, private val board: HudBoard) : HudSink by native {
    override fun sidebar(shown: Shown.Sidebar?): Boolean = if (shown == null) {
        board.hideSidebar()
        true
    } else {
        board.sidebar(
            shown.title,
            shown.lines.mapIndexed { index, line -> SidebarRow(line, shown.numbers.getOrNull(index)) },
            shown.numberStyle,
        )
    }

    override val perViewer: Boolean get() = true

    override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean = if (shown == null) {
        board.hideNametag()
        true
    } else {
        board.nametag(NametagText(shown.prefix, shown.suffix), perViewer)
    }

    override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean = if (shown == null) {
        board.hideBelowName()
        true
    } else {
        board.belowName(shown.text, perViewer)
    }

    override fun release() {
        board.close()
    }
}
