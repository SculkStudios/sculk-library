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
import studio.sculk.annotation.SculkInternal
import studio.sculk.packet.Packets
import studio.sculk.packet.packets
import studio.sculk.paper.PaperRuntime
import studio.sculk.presentation.BoardViewer
import studio.sculk.presentation.HudBoard
import studio.sculk.presentation.HudBoards
import studio.sculk.presentation.ViewerBoard
import studio.sculk.presentation.ViewerBoards
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

/**
 * Sidebars, nametags and below-name lines drawn with packets, for a `Huds` on any server, Folia
 * included. Hand it to `Huds(runtime, placeholders, text, boards)`: the HUD renders
 * the same templates and placeholders and sends only what changed, but the server's scoreboards are
 * never touched. Every player's sidebar is their own objective; each nametag is a team, and each
 * below-name line a score, sent to every player. Names are unique to this instance, so they never
 * meet another plugin's.
 *
 * It yields, like the native surfaces, while the main board puts the player in a team or holds the
 * below-name slot, and the sidebar while another plugin has given the player its own board. Another
 * plugin's packet teams cannot be seen: the last to reach a client wins there.
 *
 * A nametag or below-name template that uses a relational placeholder (`PlaceholderRegistry.relational`),
 * such as an ally or enemy colour, is rendered for each viewer, and each viewer's client gets its own
 * text; one without is rendered once for everyone.
 *
 * Thread-safe. Everything it shows is removed when the scope closes; a player who leaves loses their
 * nametag and below-name line for everyone else.
 */
@OptIn(SculkInternal::class)
@SculkExperimental
public class PacketBoards private constructor(packets: Packets, scope: ResourceScope, server: BoardServer) :
    ViewerBoards,
    HudBoards {
    private val engine = BoardEngine(packets, server, "%06x".format(ThreadLocalRandom.current().nextInt(1 shl 24)))

    init {
        scope.onClose { engine.close() }
    }

    /** Boards for [plugin]'s players, which learn of joins and quits from the server and read its main board to yield. */
    public constructor(plugin: Plugin, packets: Packets, scope: ResourceScope) : this(packets, scope, MainBoard) {
        val listener = Viewers(engine)
        plugin.server.pluginManager.registerEvents(listener, plugin)
        scope.onClose { HandlerList.unregisterAll(listener) }
        Bukkit.getOnlinePlayers().forEach { engine.joined(it.uniqueId) }
    }

    /**
     * Boards with no server, for tests over `FakePackets` and for platforms Sculk does not listen
     * on: report players with [joined] and [left], and draw with [open]. Nothing yields, since there
     * is no main board to read.
     */
    public constructor(packets: Packets, scope: ResourceScope) : this(packets, scope, BoardServer.None)

    override fun attach(player: Player, redraw: () -> Unit): HudBoard = attach(player.uniqueId, player.name, redraw)

    @SculkInternal
    override fun open(player: Player, appeared: (viewer: BoardViewer) -> Unit): ViewerBoard =
        engine.open(player.uniqueId, player.name, appeared)

    /** The drawing for the player [viewer] named [entry], as [open] makes it for a HUD. */
    public fun attach(viewer: UUID, entry: String, redraw: () -> Unit = {}): HudBoard = engine.open(viewer, entry) { redraw() }

    /** [viewer] is online and receives every nametag and below-name line from now; a second call does nothing. */
    public fun joined(viewer: UUID) {
        engine.joined(viewer)
    }

    /** [viewer] went offline; their client forgot everything. */
    public fun left(viewer: UUID) {
        engine.left(viewer)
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

/**
 * Packet boards over the runtime's one [Packets] engine, ending with [runtime]. Without
 * one, an [UnsupportedCapability][SculkFailure.UnsupportedCapability] that says to keep the
 * native surfaces, which need no backend on Paper and Canvas.
 */
@SculkExperimental
public fun packetBoards(runtime: PaperRuntime): SculkResult<PacketBoards> = when (val found = packets(runtime)) {
    is SculkResult.Success -> SculkResult.success(PacketBoards(runtime.plugin, found.value, runtime.scope.resources))

    is SculkFailure -> SculkFailure.UnsupportedCapability(
        "Packet-backed sidebars, nametags and below-name lines",
        "no packet backend: ${(found as? SculkFailure.UnsupportedCapability)?.reason ?: found.message}",
        hint = "Keep the native surfaces (Huds without boards) on Paper and Canvas, or install PacketEvents " +
            "and add sculk-packets-packetevents for Folia.",
    )
}
