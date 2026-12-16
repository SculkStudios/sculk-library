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
import java.util.UUID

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

    // Each acquisition has its own identity, even when the same HUD hides and shows again.
    private class Lease(val main: Scoreboard, @Volatile var latest: Shown.Sidebar) {
        @Volatile var board: Scoreboard? = null

        // Only the global owner writes the objective and its line cache.
        var objective: Objective? = null
        var filled: Shown.Sidebar? = null
    }

    @Volatile private var lease: Lease? = null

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
        val main = names.main()
        val current = player.scoreboard
        val active = lease
        if (current !== main && current !== active?.board) {
            release()
            return false
        }
        val request = active ?: Lease(main, shown).also { lease = it }
        request.latest = shown
        request.board?.let { if (current === main) player.scoreboard = it }
        tasks.onGlobal {
            if (lease !== request) return@onGlobal
            val objective = request.objective
            if (objective == null) create(request) else fill(request, objective)
        }
        // A queued assignment can still lose to a foreign board before the player's next tick.
        return request.board === player.scoreboard
    }

    // A scoreboard team is the same for every viewer, so the native path never draws per viewer.
    override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean = names.nametag(player.name, shown)

    override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean = names.belowName(player.name, shown?.text)

    // Canvas requires creating the board, like every scoreboard write, on the global tick.
    private fun create(request: Lease) {
        val (created, made) = newSidebar(request.latest.title)
        made.setDisplaySlot(DisplaySlot.SIDEBAR)
        request.filled = null
        fill(request, made)
        if (lease !== request) return
        names.adopt(created)
        request.objective = made
        request.board = created
        // Release either saw the published board and dropped it, or invalidated this lease before publication.
        if (lease !== request) {
            names.drop(created)
            return
        }
        tasks.onEntity(player) {
            if (lease !== request) return@onEntity
            val current = player.scoreboard
            if (current === request.main) {
                player.scoreboard = created
            } else if (current !== created) {
                release()
            }
        }
    }

    private fun fill(request: Lease, objective: Objective) {
        // Reading a score's name or format back converts it from the server's text each time, so lines unchanged
        // since the last fill of this objective are skipped without asking.
        val shown = request.latest
        val before = request.filled
        request.filled = shown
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
        val active = lease ?: return
        lease = null
        val ours = active.board ?: return
        names.drop(ours)
        if (player.isOnline && player.scoreboard === ours) player.scoreboard = active.main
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

    override fun nametagFor(viewer: UUID, text: NametagText): Boolean = (board as? ViewerBoard)?.nametagFor(viewer, text) ?: true

    override fun belowNameFor(viewer: UUID, text: Component): Boolean = (board as? ViewerBoard)?.belowNameFor(viewer, text) ?: true

    override fun release() {
        board.close()
    }
}
