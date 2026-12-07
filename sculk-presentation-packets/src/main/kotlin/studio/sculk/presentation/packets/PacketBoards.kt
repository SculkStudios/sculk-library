package studio.sculk.presentation.packets

import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Scoreboard
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.packet.Packets
import studio.sculk.presentation.HudBoard
import studio.sculk.presentation.HudBoards
import studio.sculk.runtime.SculkRuntime
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

/**
 * Sidebars, nametags and below-name lines drawn with packets, for a `Huds` on any server, Folia
 * included (ADR-0023). Hand it to `Huds(plugin, scope, placeholders, text, boards)`: the HUD renders
 * the same templates and placeholders and sends only what changed, but the server's scoreboards are
 * never touched. Every player's sidebar is their own objective; each nametag is a team, and each
 * below-name line a score, sent to every player. Names are unique to this instance, so they never
 * meet another plugin's.
 *
 * It yields, like the native surfaces, while the main board puts the player in a team or holds the
 * below-name slot, and the sidebar while another plugin has given the player its own board. Another
 * plugin's packet teams cannot be seen: the last to reach a client wins there.
 *
 * Thread-safe. Everything it shows is removed when [scope] closes; a player who leaves loses their
 * nametag and below-name line for everyone else.
 */
@SculkExperimental
public class PacketBoards(plugin: Plugin, packets: Packets, scope: ResourceScope) : HudBoards {
    private val engine = BoardEngine(packets, MainBoard, "%06x".format(ThreadLocalRandom.current().nextInt(1 shl 24)))
    private val listener = Viewers(engine)

    init {
        plugin.server.pluginManager.registerEvents(listener, plugin)
        Bukkit.getOnlinePlayers().forEach { engine.joined(it.uniqueId) }
        scope.onClose {
            HandlerList.unregisterAll(listener)
            engine.close()
        }
    }

    override fun open(player: Player): HudBoard = engine.open(player.uniqueId, player.name)

    @SculkExperimental
    public companion object {
        /**
         * Boards over the packet backend [Packets] finds for [runtime], ending with [scope]. Without
         * one, an [UnsupportedCapability][SculkFailure.UnsupportedCapability] that says to keep the
         * native surfaces, which need no backend on Paper and Canvas.
         */
        public fun find(plugin: Plugin, runtime: SculkRuntime, scope: SculkScope = runtime.scope): SculkResult<PacketBoards> =
            when (val found = Packets(runtime, scope)) {
                is SculkResult.Success -> SculkResult.success(PacketBoards(plugin, found.value, scope.resources))

                is SculkFailure -> SculkFailure.UnsupportedCapability(
                    "Packet-backed sidebars, nametags and below-name lines",
                    "no packet backend: ${(found as? SculkFailure.UnsupportedCapability)?.reason ?: found.message}",
                    hint = "Keep the native surfaces (Huds without boards) on Paper and Canvas, or install PacketEvents " +
                        "and add sculk-packets-packetevents for Folia.",
                )
            }
    }

    private class Viewers(private val engine: BoardEngine) : Listener {
        // Before other plugins' join handlers, which may show a HUD.
        @EventHandler(priority = EventPriority.LOWEST)
        fun onJoin(event: PlayerJoinEvent) {
            engine.joined(event.player.uniqueId)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            engine.left(event.player.uniqueId)
        }
    }
}

/**
 * The main board, read only, which Folia allows too. A read that fails counts as nothing there, so
 * the packet surfaces show rather than wait on a board they cannot see.
 */
private object MainBoard : BoardServer {
    private val main: Scoreboard? get() = runCatching { Bukkit.getScoreboardManager().mainScoreboard }.getOrNull()

    override fun seesMainBoard(viewer: UUID): Boolean = runCatching {
        val board = main ?: return true
        Bukkit.getPlayer(viewer)?.scoreboard?.let { it === board } ?: true
    }.getOrDefault(true)

    override fun inTeam(entry: String): Boolean = runCatching { main?.getEntryTeam(entry) != null }.getOrDefault(false)

    override fun belowNameTaken(): Boolean = runCatching { main?.getObjective(DisplaySlot.BELOW_NAME) != null }.getOrDefault(false)

    override fun mainSidebar(): String? = runCatching { main?.getObjective(DisplaySlot.SIDEBAR)?.name }.getOrNull()
}
