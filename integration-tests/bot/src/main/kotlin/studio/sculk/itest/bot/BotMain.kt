package studio.sculk.itest.bot

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.network.Session
import org.geysermc.mcprotocollib.network.session.ClientNetworkSession
import org.geysermc.mcprotocollib.network.event.session.DisconnectedEvent
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter
import org.geysermc.mcprotocollib.network.factory.ClientNetworkSessionFactory
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction
import org.cloudburstmc.math.vector.Vector3d
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundInteractPacket
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand
import org.geysermc.mcprotocollib.protocol.data.game.inventory.SpreadItemAction
import org.geysermc.mcprotocollib.protocol.data.game.inventory.FillStackAction
import org.geysermc.mcprotocollib.protocol.data.game.inventory.CreativeGrabAction
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerAction
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerActionType
import org.geysermc.mcprotocollib.protocol.data.game.inventory.DropItemAction
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ShiftClickItemAction
import org.geysermc.mcprotocollib.protocol.data.game.item.HashedStack
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes
import org.cloudburstmc.nbt.NbtMap
import org.cloudburstmc.nbt.NbtType
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundClearDialogPacket
import org.geysermc.mcprotocollib.protocol.packet.common.serverbound.ServerboundCustomClickActionPacket
import org.geysermc.mcprotocollib.protocol.packet.common.serverbound.ServerboundCustomPayloadPacket
import net.kyori.adventure.key.Key
import java.util.HexFormat
import org.geysermc.mcprotocollib.protocol.data.game.BossBarAction
import org.geysermc.mcprotocollib.protocol.data.game.scoreboard.ObjectiveAction
import org.geysermc.mcprotocollib.protocol.data.game.scoreboard.ScoreboardPosition
import org.geysermc.mcprotocollib.protocol.data.game.scoreboard.TeamAction
import org.geysermc.mcprotocollib.protocol.data.game.chat.numbers.BlankFormat
import org.geysermc.mcprotocollib.protocol.data.game.chat.numbers.FixedFormat
import org.geysermc.mcprotocollib.protocol.data.game.chat.numbers.StyledFormat
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundBossEventPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundCommandSuggestionsPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundCommandsPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundLoginPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.border.ClientboundInitializeBorderPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.border.ClientboundSetBorderCenterPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.border.ClientboundSetBorderLerpSizePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.border.ClientboundSetBorderSizePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundTabListPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.scoreboard.ClientboundResetScorePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.scoreboard.ClientboundSetDisplayObjectivePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.scoreboard.ClientboundSetObjectivePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.scoreboard.ClientboundSetPlayerTeamPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.scoreboard.ClientboundSetScorePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.title.ClientboundClearTitlesPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.title.ClientboundSetActionBarTextPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.title.ClientboundSetSubtitleTextPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.title.ClientboundSetTitleTextPacket
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundUpdateTagsPacket
import org.geysermc.mcprotocollib.protocol.packet.configuration.clientbound.ClientboundRegistryDataPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundShowDialogGamePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundSystemChatPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundPlayerPositionPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerClosePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetContentPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetSlotPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundMerchantOffersPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundOpenScreenPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundChatCommandPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundCommandSuggestionPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundPlayerLoadedPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClosePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundRenameItemPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundSelectTradePacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundAcceptTeleportationPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundPlayerInputPacket
import java.io.PrintStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess


/** Longer than a tick, so Paper has made a shown dialog's callbacks live before the client answers. */
private const val HUMAN_DELAY_MILLIS = 200L

/** The slot number of a click outside the window. */
private const val OUTSIDE = -999

/** One client tick. */
private const val TICK_MILLIS = 50L

/**
 * A headless client for the server suites (ADR-0029). It joins `host port` as `name`, prints what
 * it sees as one tab-separated event per line on stdout, and acts on one command per line on stdin:
 *
 * - events: `JOINED`, `WINDOW id type title`, `CONTENT id state slot:name...`, `SLOT id state slot name`,
 *   `CLOSED id`, `TRADES id result` (each offer's result as `namexamount`, `|`-separated), `CHAT text`, `DIALOG title buttons inputs body type entries base` (labels, `key:type`, text or `item:id`, the dialog type, and a list's entry titles or `#id`, each `|`-separated; base is `pause=… after=… external=…`),
 *   `DIALOGACTION type value` (a pressed button the client handles itself: open_url, copy_to_clipboard, run_command, which it then sends, or suggest_command),
 *   `DIALOGCLOSED`, `DIALOGTAG tag dialogs` (`,`-separated keys), `ACTIONBAR text`, `BOSSBAR uuid ADD|REMOVE|UPDATE_TITLE|UPDATE_HEALTH title progress`,
 *   `DISPLAY id type x y z`, `DISPLAYDATA id index=kind:value...`, `DISPLAYMOVE id x y z`, `DISPLAYGONE id` (see EntityWatch),
 *   `MANNEQUIN id uuid headYaw`, `MANNEQUINNAME id text`, `MANNEQUINDESC id text`, `MANNEQUINSKIN id textures`, `MANNEQUINHEAD id yaw`, `MANNEQUINGONE id` (see MannequinWatch),
 *   `PLAYERINFO uuid name listed textures`, `PLAYERINFOGONE uuid`, `PLAYER id uuid x y z`, `PLAYERDATA id index=kind:value...`, `PLAYEREQUIP id slot=item...`, `PLAYERHEAD id yaw`, `PLAYERGONE id`, `TEAMRULES member nametag collision` (see PlayerWatch),
 *   `PARTICLE type x y z count data`, `SOUND name category volume pitch where`, `POSTEFFECTS keys`, `WAYPOINT op uuid style color at` (see EffectWatch),
 *   `BLOCK x y z state`, `ENTITY id type x y z`, `ENTITYDATA id index=kind:value...`, `ENTITYMOVE id x y z`, `ENTITYGONE id` (see PacketWatch),
 *   `PASSENGERS vehicle ids`, `LEASH entity holder`, `BLOCKENTITY x y z type nbt` (see RidingWatch),
 *   `TITLE title subtitle`, `TITLECLEARED`, `NAMETAG player prefix suffix`, `BELOWNAME player text`, `TAB header footer`, `SIDEBAR title lines` (lines top to bottom, `|`-separated, empty when none shows),
 *   `SIDEBARNUMBERS format numbers` (the objective's format, BLANK, STYLED:color, FIXED:text or NONE, and each line's number or fixed text),
 *   `SIGNEDITOR x y z`, `OPENBOOK hand title pages`, `TABNAME uuid text`, `TABORDER uuid order`, `TABLISTED uuid listed`, `TABLATENCY uuid ms` (see UiWatch),
 *   `PACK`, `PACKFETCH`, `PACKSTATUS`, `PACKPOP` (see PackWatch, which answers offers as the optional argument `packs=LOAD|DECLINE|SILENT` says),
 *   `ADVANCEMENT id toast title`, `ADVANCEMENTPROGRESS id achieved/total`, `ADVANCEMENTGONE id` (see AdvancementWatch),
 *   `COOKIESTORE key hex`, `COOKIEREQ key`, `TRANSFER host port`, `LINKS type=url|...` (see ConnectionWatch; transfers are never followed),
 *   `BURST n` (a burst was sent in full), `DISCONNECTED reason`;
 * - commands: `CLICK slot LEFT|RIGHT|SHIFT|DROP|DROPALL|DOUBLE|SWAP|MIDDLE|HOTBAR n` (slot -999 is outside the window),
 *   `DRAG LEFT|RIGHT|MIDDLE slot...` (a whole drag: begin, each slot, end), `RAWCLICK window state slot TYPE ACTION`
 *   (any click as a modified client sends it, with mcprotocollib's ContainerActionType and action names), `CLOSE`, `COMMAND text`, `CHAT text`,
 *   `CUSTOMCLICK key` (see ChatWatch, which also reports `PLAYERCHAT` and `CHATCLICK`),
 *   `ATTACK entityId` and `INTERACT entityId [MAIN_HAND|OFF_HAND]` (a left and a right click on an entity),
 *   `BURST n command...` (the command n times back to back) and `BURST n perSecond command...` (n times at that rate),
 *   `RENAME text` (an anvil's rename field), `TRADE index` (select a merchant offer), `DIALOGCLICK label key=value...` (each value typed as the dialog declares its input),
 *   `DIALOGREPLAY label key=value...` (that button of the dialog shown before this one: a forged, out-of-order press), `DIALOGENTRY index` (open a list's entry),
 *   `SIGN line...` (close the open sign editor with up to four lines, as Done would),
 *   `PAYLOAD channel hex` (a plugin message, as a modified client can send), `PACKMODE LOAD|LATE|DECLINE|SILENT` (for later offers),
 *   `COOKIESET key hex` (replace a cookie in the client's jar, as a modified client can),
 *   `SNEAK ON|OFF` (holds or releases sneak, which dismounts a riding player),
 *   `INPUT key,...|NONE` (holds exactly those of forward, backward, left, right, jump, sneak, sprint), `QUIT`.
 *
 * A slot's name is its item name or custom name in plain text, `#id` for an unnamed item, and the
 * slot is left out when it is empty. Only the open window's state is tracked.
 *
 * Each optional argument `cookie=namespace:name=hex` puts a cookie in the jar before connecting.
 *
 * The optional argument `translated` says ViaVersion bridges this client to an older server, which
 * makes the client answer each teleport one tick later (see [Bot.received]).
 */
fun main(args: Array<String>) {
    val usage = "usage: host port name [packs=LOAD|LATE|DECLINE|SILENT] [cookie=ns:name=hex...] [translated]"
    require(args.size >= 3) { usage }
    val options = args.drop(3)
    require(options.all { it.startsWith("packs=") || it.startsWith("cookie=") || it == "translated" }) { usage }
    val out = PrintStream(System.out, true, Charsets.UTF_8)
    val cookies = options.filter { it.startsWith("cookie=") }.associate(ConnectionWatch::parse)
    val bot = Bot(out, options.firstOrNull { it.startsWith("packs=") }?.removePrefix("packs=") ?: "SILENT", "translated" in options, cookies)
    bot.connect(args[0], args[1].toInt(), args[2])
    System.`in`.bufferedReader(Charsets.UTF_8).lineSequence().forEach { line ->
        if (!bot.command(line)) {
            bot.quit()
            exitProcess(0)
        }
    }
    bot.quit()
    exitProcess(0)
}

private class Bot(private val out: PrintStream, packMode: String, private val translated: Boolean, cookies: Map<String, ByteArray>) {
    private val plain = PlainTextComponentSerializer.plainText()
    private val entities = EntityWatch { fields -> emit(*fields.toTypedArray()) }
    private val mannequins = MannequinWatch { fields -> emit(*fields.toTypedArray()) }
    private val playerWatch = PlayerWatch { fields -> emit(*fields.toTypedArray()) }
    private val effects = EffectWatch { fields -> emit(*fields.toTypedArray()) }
    private val packets = PacketWatch { fields -> emit(*fields.toTypedArray()) }
    private val riding = RidingWatch { fields -> emit(*fields.toTypedArray()) }
    private val ui = UiWatch({ session.send(it) }) { fields -> emit(*fields.toTypedArray()) }
    private val packs = PackWatch(packMode, { session.send(it) }) { fields -> emit(*fields.toTypedArray()) }
    private val chat = ChatWatch({ session.send(it) }) { fields -> emit(*fields.toTypedArray()) }
    private val advancements = AdvancementWatch { fields -> emit(*fields.toTypedArray()) }
    private val connection = ConnectionWatch(java.util.concurrent.ConcurrentHashMap(cookies), { session.send(it) }) { fields -> emit(*fields.toTypedArray()) }
    private lateinit var session: ClientNetworkSession
    private val gone = CountDownLatch(1)

    // A single thread keeps deferred teleport answers in the order the server sent the teleports.
    private val clientTick = Executors.newSingleThreadScheduledExecutor { Thread(it, "client-tick").apply { isDaemon = true } }

    @Volatile private var window = 0

    @Volatile private var stateId = 0

    @Volatile private var dialog: NbtMap? = null

    // The dialog shown before the current one, whose buttons a forged, out-of-order press replays.
    @Volatile private var previousDialog: NbtMap? = null

    // Paper makes a dialog's button callbacks live at its next tick, so an answer sent within the
    // same tick finds none and is dropped. A player cannot answer that fast; the client waits too.
    @Volatile private var dialogShownAt = 0L

    // The dialog registry as the server sent it while configuring: a dialog shown by id is the entry
    // at that index, and the server's own entries come with their data.
    private val dialogRegistry = ArrayList<Pair<String, NbtMap?>>()

    // The scoreboard as the client keeps it: objective titles, scores per objective, and which shows.
    private val objectives = HashMap<String, String>()
    private val formats = HashMap<String, String>()
    private val scores = HashMap<String, HashMap<String, Pair<Int, String>>>()

    // What a client draws around each name: its team's prefix and suffix, and the below-name text,
    // reported only when it changes.
    private class Team(var prefix: String = "", var suffix: String = "", val members: MutableSet<String> = HashSet())

    private val teams = HashMap<String, Team>()
    private val nametags = HashMap<String, String>()
    private var belowName: String? = null
    private val fixed = HashMap<String, HashMap<String, String>>()
    private val belowNames = HashMap<String, String>()
    private var sidebar: String? = null

    // The server sends a title's subtitle first; the title packet is what makes it show.
    private var subtitle = ""
    private var lastSidebar: String? = null
    private var lastNumbers: String? = null

    fun connect(host: String, port: Int, name: String) {
        session = ClientNetworkSessionFactory.factory().setAddress(host, port).setProtocol(Protocols.create(name)).create()
        // A transfer is reported for the test to check, never followed to another server.
        session.setFlag(org.geysermc.mcprotocollib.protocol.MinecraftConstants.FOLLOW_TRANSFERS, false)
        session.addListener(
            object : SessionAdapter() {
                override fun packetReceived(session: Session, packet: Packet) = received(packet)

                override fun disconnected(event: DisconnectedEvent) {
                    emit("DISCONNECTED", plain.serialize(event.reason))
                    gone.countDown()
                }
            },
        )
        session.connect(true)
    }

    private fun received(packet: Packet) {
        // Before the display watch, which consumes every entity add, data and remove packet.
        if (packs.received(packet)) return
        if (connection.received(packet)) return
        mannequins.received(packet)
        chat.received(packet)
        advancements.received(packet)
        playerWatch.received(packet)
        effects.received(packet)
        packets.received(packet)
        riding.received(packet)
        ui.received(packet)
        if (entities.received(packet)) return
        when (packet) {
            is ClientboundLoginPacket -> emit("JOINED")
            is ClientboundInitializeBorderPacket -> emit(
                "BORDER",
                "INIT",
                packet.newCenterX.toString(),
                packet.newCenterZ.toString(),
                packet.newSize.toString(),
                packet.lerpTime.toString(),
            )
            is ClientboundSetBorderCenterPacket -> emit("BORDER", "CENTER", packet.newCenterX.toString(), packet.newCenterZ.toString())
            is ClientboundSetBorderSizePacket -> emit("BORDER", "SIZE", packet.size.toString())
            is ClientboundSetBorderLerpSizePacket -> emit("BORDER", "LERP", packet.oldSize.toString(), packet.newSize.toString(), packet.lerpTime.toString())
            is ClientboundPlayerPositionPacket -> {
                val at = packet.position
                val answer = {
                    session.send(ServerboundAcceptTeleportationPacket(packet.id, at.x, at.y, at.z, packet.yRot, packet.xRot))
                    session.send(ServerboundPlayerLoadedPacket.INSTANCE)
                }
                // ViaVersion turns this into an acceptance and a move, which Paper 1.21.4 checks against the
                // position at its last tick: answered within that tick, the move fails and is teleported back,
                // a loop that floods the server on loopback until it kicks us. Answer a tick later instead.
                if (translated) clientTick.schedule(answer, TICK_MILLIS, TimeUnit.MILLISECONDS) else answer()
            }
            is ClientboundOpenScreenPacket -> {
                window = packet.containerId
                emit("WINDOW", packet.containerId.toString(), packet.type.name, plain.serialize(packet.title))
            }
            is ClientboundContainerSetContentPacket -> if (packet.containerId == window) {
                stateId = packet.stateId
                val slots = packet.items.withIndex().mapNotNull { (slot, item) -> name(item)?.let { "$slot:$it" } }
                emit("CONTENT", packet.containerId.toString(), packet.stateId.toString(), *slots.toTypedArray())
            }
            is ClientboundContainerSetSlotPacket -> if (packet.containerId == window) {
                stateId = packet.stateId
                emit("SLOT", packet.containerId.toString(), packet.stateId.toString(), packet.slot.toString(), name(packet.item) ?: "")
            }
            is ClientboundContainerClosePacket -> emit("CLOSED", packet.containerId.toString())
            is ClientboundMerchantOffersPacket -> emit(
                "TRADES",
                packet.containerId.toString(),
                packet.offers.joinToString("|") { offer -> "${name(offer.result) ?: ""}x${offer.result.amount}" },
            )
            is ClientboundSystemChatPacket -> if (!packet.isOverlay) emit("CHAT", plain.serialize(packet.content))
            is ClientboundCommandSuggestionsPacket -> emit("SUGGESTIONS", *CommandWatch.suggestions(packet).toTypedArray())
            is ClientboundCommandsPacket -> {
                emit("TREE", *CommandWatch.tree(packet).toTypedArray())
                emit("RESTRICTED", *CommandWatch.restricted(packet).toTypedArray())
            }
            is ClientboundShowDialogGamePacket -> {
                val shown = if (packet.dialog.isCustom) packet.dialog.custom() else dialogRegistry.getOrNull(packet.dialog.id())?.second
                if (shown == null) {
                    emit("ERROR", "a dialog by id ${packet.dialog.id()} the registry did not send")
                } else {
                    showDialog(shown)
                }
            }
            is ClientboundRegistryDataPacket -> if (packet.registry.asString() == "minecraft:dialog") {
                dialogRegistry.clear()
                packet.entries.forEach { dialogRegistry += it.id.asString() to (it.data as? NbtMap) }
            }
            is ClientboundUpdateTagsPacket -> packet.tags.entries.firstOrNull { it.key.asString() == "minecraft:dialog" }?.value?.forEach { (tag, ids) ->
                emit("DIALOGTAG", tag.asString(), ids.joinToString(",") { dialogRegistry.getOrNull(it)?.first ?: "#$it" })
            }
            is ClientboundSetActionBarTextPacket -> emit("ACTIONBAR", plain.serialize(packet.text))
            is ClientboundSetSubtitleTextPacket -> subtitle = plain.serialize(packet.text)
            is ClientboundSetTitleTextPacket -> emit("TITLE", plain.serialize(packet.text), subtitle)
            is ClientboundClearTitlesPacket -> {
                subtitle = ""
                emit("TITLECLEARED")
            }
            is ClientboundBossEventPacket -> emit(
                "BOSSBAR",
                packet.uuid.toString(),
                packet.action.name,
                packet.title?.let { plain.serialize(it) } ?: "",
                if (packet.action == BossBarAction.ADD || packet.action == BossBarAction.UPDATE_HEALTH) packet.health.toString() else "",
            )
            is ClientboundTabListPacket -> emit("TAB", plain.serialize(packet.header), plain.serialize(packet.footer))
            is ClientboundSetObjectivePacket -> {
                when (packet.action) {
                    ObjectiveAction.REMOVE -> {
                        objectives.remove(packet.name)
                        formats.remove(packet.name)
                        scores.remove(packet.name)
                        fixed.remove(packet.name)
                        if (belowName == packet.name) belowName = null
                    }
                    else -> {
                        objectives[packet.name] = packet.displayName?.let { plain.serialize(it) }.orEmpty()
                        formats[packet.name] = when (val format = packet.numberFormat) {
                            is BlankFormat -> "BLANK"
                            is StyledFormat -> "STYLED:" + format.style.getString("color", "")
                            is FixedFormat -> "FIXED:" + text(format.value)
                            else -> "NONE"
                        }
                    }
                }
                sidebarChanged()
                belowNamesChanged()
            }
            is ClientboundSetDisplayObjectivePacket -> when (packet.position) {
                ScoreboardPosition.SIDEBAR -> {
                    sidebar = packet.name.ifEmpty { null }
                    sidebarChanged()
                }
                ScoreboardPosition.BELOW_NAME -> {
                    belowName = packet.name.ifEmpty { null }
                    belowNamesChanged()
                }
                else -> {}
            }
            is ClientboundSetScorePacket -> {
                scores.getOrPut(packet.objective) { HashMap() }[packet.owner] = packet.value to (packet.display?.let { plain.serialize(it) } ?: packet.owner)
                val format = packet.numberFormat
                val byOwner = fixed.getOrPut(packet.objective) { HashMap() }
                if (format is FixedFormat) byOwner[packet.owner] = text(format.value) else byOwner.remove(packet.owner)
                sidebarChanged()
                belowNamesChanged()
            }
            is ClientboundResetScorePacket -> {
                if (packet.objective == null) scores.values.forEach { it.remove(packet.owner) } else scores[packet.objective]?.remove(packet.owner)
                if (packet.objective == null) fixed.values.forEach { it.remove(packet.owner) } else fixed[packet.objective]?.remove(packet.owner)
                sidebarChanged()
                belowNamesChanged()
            }
            is ClientboundSetPlayerTeamPacket -> {
                val team = teams.getOrPut(packet.teamName) { Team() }
                val touched = HashSet(team.members)
                when (packet.action) {
                    TeamAction.CREATE, TeamAction.UPDATE -> {
                        team.prefix = text(packet.playerPrefix)
                        team.suffix = text(packet.playerSuffix)
                    }
                    TeamAction.REMOVE -> {
                        teams.remove(packet.teamName)
                        team.members.clear()
                    }
                    else -> {}
                }
                val players = packet.players?.filterNotNull().orEmpty()
                when (packet.action) {
                    TeamAction.CREATE, TeamAction.ADD_PLAYER -> team.members.addAll(players)
                    TeamAction.REMOVE_PLAYER -> team.members.removeAll(players.toSet())
                    else -> {}
                }
                (touched + players).forEach(::nametagChanged)
            }
            is ClientboundClearDialogPacket -> {
                dialog = null
                emit("DIALOGCLOSED")
            }
        }
    }

    /** Runs one command; false means quit. */
    fun command(line: String): Boolean {
        val parts = line.split('\t')
        when (parts[0]) {
            "BURST" -> return burst(parts)
            "CLICK" -> click(parts[1].toInt(), parts[2], parts.getOrNull(3)?.toInt())
            "DRAG" -> drag(parts[1], parts.drop(2).map(String::toInt))
            "RAWCLICK" -> rawClick(parts[1].toInt(), parts[2].toInt(), parts[3].toInt(), ContainerActionType.valueOf(parts[4]), parts[5])
            "CLOSE" -> session.send(ServerboundContainerClosePacket(window))
            "COMMAND" -> session.send(ServerboundChatCommandPacket(parts[1].removePrefix("/")))
            "SUGGEST" -> session.send(ServerboundCommandSuggestionPacket(parts[1].toInt(), parts[2]))
            "CHAT" -> chat.say(parts[1])
            "CUSTOMCLICK" -> chat.click(parts[1])
            "RENAME" -> session.send(ServerboundRenameItemPacket(parts.getOrElse(1) { "" }))
            "TRADE" -> session.send(ServerboundSelectTradePacket(parts[1].toInt()))
            "DIALOGCLICK" -> answer(parts[1], parts.drop(2).associate { it.substringBefore('=') to it.substringAfter('=') })
            "DIALOGREPLAY" -> answer(parts[1], parts.drop(2).associate { it.substringBefore('=') to it.substringAfter('=') }, stale = true)
            "DIALOGENTRY" -> openEntry(parts[1].toInt())
            "SIGN" -> ui.sign(parts.drop(1))
            "ATTACK" -> session.send(MannequinWatch.attack(parts[1].toInt()))
            "INTERACT" -> session.send(interact(parts[1].toInt(), Hand.valueOf(parts.getOrElse(2) { "MAIN_HAND" })))
            "PAYLOAD" -> session.send(ServerboundCustomPayloadPacket(Key.key(parts[1]), HexFormat.of().parseHex(parts[2])))
            "PACKMODE" -> packs.mode = parts[1]
            "COOKIESET" -> connection.set(Key.key(parts[1]).asString(), HexFormat.of().parseHex(parts[2]))
            "SNEAK" -> session.send(ServerboundPlayerInputPacket(false, false, false, false, false, parts[1] == "ON", false))
            "INPUT" -> session.send(input(parts.getOrElse(1) { "NONE" }.lowercase().split(',').toSet()))
            "QUIT" -> return false
            else -> emit("ERROR", "unknown command '${parts[0]}'")
        }
        return true
    }

    private fun input(keys: Set<String>) = ServerboundPlayerInputPacket(
        "forward" in keys,
        "backward" in keys,
        "left" in keys,
        "right" in keys,
        "jump" in keys,
        "sneak" in keys,
        "sprint" in keys,
    )

    // The carried item and changed slots are the client's prediction; sending none makes the
    // server resynchronise the window after applying the click, which is what a test wants to see.
    private fun click(slot: Int, kind: String, hotbar: Int?) {
        val (type, action) = when (kind) {
            "LEFT" -> ContainerActionType.CLICK_ITEM to ClickItemAction.LEFT_CLICK
            "RIGHT" -> ContainerActionType.CLICK_ITEM to ClickItemAction.RIGHT_CLICK
            "SHIFT" -> ContainerActionType.SHIFT_CLICK_ITEM to ShiftClickItemAction.LEFT_CLICK
            "DROP" -> ContainerActionType.DROP_ITEM to DropItemAction.DROP_FROM_SELECTED
            "DROPALL" -> ContainerActionType.DROP_ITEM to DropItemAction.DROP_SELECTED_STACK
            "DOUBLE" -> ContainerActionType.FILL_STACK to FillStackAction.FILL
            "SWAP" -> ContainerActionType.MOVE_TO_HOTBAR_SLOT to MoveToHotbarAction.OFF_HAND
            "MIDDLE" -> ContainerActionType.CREATIVE_GRAB_MAX_STACK to CreativeGrabAction.GRAB
            "HOTBAR" -> ContainerActionType.MOVE_TO_HOTBAR_SLOT to MoveToHotbarAction.from(requireNotNull(hotbar) { "HOTBAR needs a slot" })
            else -> error("unknown click '$kind'")
        }
        send(window, stateId, slot, type, action)
    }

    private fun send(window: Int, state: Int, slot: Int, type: ContainerActionType, action: ContainerAction) {
        session.send(ServerboundContainerClickPacket(window, state, slot, type, action, null as HashedStack?, emptyMap<Int, HashedStack>()))
    }

    private fun drag(button: String, slots: List<Int>) {
        fun step(phase: String) = SpreadItemAction.valueOf("${button}_MOUSE_$phase")
        send(window, stateId, OUTSIDE, ContainerActionType.SPREAD_ITEM, step("BEGIN_DRAG"))
        slots.forEach { send(window, stateId, it, ContainerActionType.SPREAD_ITEM, step("ADD_SLOT")) }
        send(window, stateId, OUTSIDE, ContainerActionType.SPREAD_ITEM, step("END_DRAG"))
    }

    private fun rawClick(window: Int, state: Int, slot: Int, type: ContainerActionType, action: String) {
        val kind: Class<out ContainerAction> = when (type) {
            ContainerActionType.CLICK_ITEM -> ClickItemAction::class.java
            ContainerActionType.SHIFT_CLICK_ITEM -> ShiftClickItemAction::class.java
            ContainerActionType.MOVE_TO_HOTBAR_SLOT -> MoveToHotbarAction::class.java
            ContainerActionType.CREATIVE_GRAB_MAX_STACK -> CreativeGrabAction::class.java
            ContainerActionType.DROP_ITEM -> DropItemAction::class.java
            ContainerActionType.SPREAD_ITEM -> SpreadItemAction::class.java
            ContainerActionType.FILL_STACK -> FillStackAction::class.java
        }
        send(window, state, slot, type, kind.enumConstants.first { (it as Enum<*>).name == action })
    }

    // As fast as one client can write, or paced to a rate: the load a macro or a flooding client puts on a handler.
    private fun burst(parts: List<String>): Boolean {
        val times = parts[1].toInt()
        val paced = parts.size > 3 && parts[2].toIntOrNull() != null
        val line = parts.drop(if (paced) 3 else 2).joinToString("\t")
        val gapNanos = if (paced) TimeUnit.SECONDS.toNanos(1) / parts[2].toInt() else 0L
        val start = System.nanoTime()
        repeat(times) { index ->
            val due = start + index * gapNanos
            val wait = due - System.nanoTime()
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait)
            if (!command(line)) return false
        }
        emit("BURST", times.toString())
        return true
    }

    private fun interact(id: Int, hand: Hand): Packet = ServerboundInteractPacket(id, hand, Vector3d.from(0.0, 1.0, 0.0), false)

    // Reports the sidebar the client would draw, highest score first, only when it differs.
    private fun text(component: Component?): String = component?.let(plain::serialize).orEmpty()

    private fun nametagChanged(owner: String) {
        val team = teams.values.firstOrNull { owner in it.members }
        val shown = "${team?.prefix.orEmpty()}\t${team?.suffix.orEmpty()}"
        if (nametags.put(owner, shown) != shown) emit("NAMETAG", owner, team?.prefix.orEmpty(), team?.suffix.orEmpty())
    }

    private fun belowNamesChanged() {
        val now = belowName?.let { fixed[it] }.orEmpty()
        for (owner in now.keys + belowNames.keys) {
            val shown = now[owner].orEmpty()
            if ((belowNames[owner] ?: "") == shown) continue
            if (shown.isEmpty()) belowNames.remove(owner) else belowNames[owner] = shown
            emit("BELOWNAME", owner, shown)
        }
    }

    // What shows at the right of each sidebar line, top first: a line's own fixed text, else its score in the
    // objective's style, else nothing; reported as the objective's format and the numbers.
    private fun sidebarNumbersChanged() {
        val shown = sidebar?.let { name ->
            val format = formats[name] ?: "NONE"
            val own = fixed[name].orEmpty()
            val numbers = scores[name].orEmpty().entries.sortedByDescending { it.value.first }.joinToString("|") { (owner, score) ->
                own[owner] ?: if (format == "BLANK") "" else "${score.first}"
            }
            "$format\t$numbers"
        } ?: "\t"
        if (shown == lastNumbers) return
        lastNumbers = shown
        val (format, numbers) = shown.split('\t', limit = 2)
        emit("SIDEBARNUMBERS", format, numbers)
    }

    private fun sidebarChanged() {
        val shown = sidebar?.let { name ->
            val lines = scores[name].orEmpty().values.sortedByDescending { it.first }.joinToString("|") { it.second }
            "${objectives[name].orEmpty()}\t$lines"
        } ?: "\t"
        if (shown != lastSidebar) {
            lastSidebar = shown
            val (title, lines) = shown.split('\t', limit = 2)
            emit("SIDEBAR", title, lines)
        }
        // After the lines, so a test that waits for the lines then finds the numbers they show with.
        sidebarNumbersChanged()
    }

    /** The buttons of a dialog in the order the client shows them, a list's or the server links' exit last. */
    private fun buttons(dialog: NbtMap): List<NbtMap> =
        listOfNotNull(dialog.getCompound("action", null), dialog.getCompound("yes", null), dialog.getCompound("no", null)) +
            dialog.getList("actions", NbtType.COMPOUND, emptyList()) + listOfNotNull(dialog.getCompound("exit_action", null))

    // The codec writes a one-element list as the element itself.
    private fun many(value: Any?): List<Any> = when (value) {
        null -> emptyList()
        is List<*> -> value.filterNotNull()
        else -> listOf(value)
    }

    // Reports a dialog: title, buttons, inputs, body (text or item:id), type, then a list's entries (titles, or ids by key).
    private fun showDialog(shown: NbtMap) {
        previousDialog = dialog
        dialog = shown
        dialogShownAt = System.nanoTime()
        val inputs = shown.getList("inputs", NbtType.COMPOUND, emptyList()).joinToString("|") { "${it.getString("key")}:${it.getString("type").substringAfter(':')}" }
        val body = many(shown["body"]).filterIsInstance<NbtMap>().joinToString("|") { part ->
            if (part.getString("type").endsWith("item")) "item:${part.getCompound("item").getString("id")}" else text(part["contents"])
        }
        val entries = many(shown["dialogs"]).joinToString("|") { entry ->
            if (entry is NbtMap) text(entry["external_title"] ?: entry["title"]) else "#$entry"
        }
        emit(
            "DIALOG",
            text(shown["title"]),
            buttons(shown).joinToString("|") { text(it["label"]) },
            inputs,
            body,
            shown.getString("type", "").substringAfter(':'),
            entries,
            "pause=${shown.getBoolean("pause", true)} after=${shown.getString("after_action", "close")} external=${text(shown["external_title"])}",
        )
    }

    // A list's entry opens on the client with no packet: the client shows the inline dialog itself.
    private fun openEntry(index: Int) {
        val shown = dialog ?: return emit("ERROR", "no dialog is open")
        val entry = many(shown["dialogs"]).getOrNull(index) ?: return emit("ERROR", "no entry $index")
        val opened = (entry as? NbtMap) ?: dialogRegistry.firstOrNull { it.first == entry.toString() }?.second
            ?: return emit("ERROR", "entry $index is $entry, which the registry did not send")
        showDialog(opened)
    }

    // As the client does: the button's custom click carries its additions plus every input's value. A
    // static action never reaches the server as a click; a command one is sent as the player typing it.
    private fun answer(label: String, values: Map<String, String>, stale: Boolean = false) {
        val shown = (if (stale) previousDialog else dialog) ?: return emit("ERROR", "no dialog is open")
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - dialogShownAt)
        if (waited < HUMAN_DELAY_MILLIS) Thread.sleep(HUMAN_DELAY_MILLIS - waited)
        val button = buttons(shown).firstOrNull { text(it["label"]) == label } ?: return emit("ERROR", "no button '$label'")
        val action = button.getCompound("action")
        val kind = action.getString("type").substringAfter(':')
        if (!kind.endsWith("custom")) {
            val value = action.getString("url", null) ?: action.getString("value", null) ?: action.getString("command", "")
            emit("DIALOGACTION", kind, value)
            if (kind == "run_command") session.send(ServerboundChatCommandPacket(value.removePrefix("/")))
            return
        }
        val payload = action.getCompound("additions", NbtMap.EMPTY).toBuilder()
        shown.getList("inputs", NbtType.COMPOUND, emptyList()).forEach { input ->
            val key = input.getString("key")
            val value = values[key] ?: return@forEach
            when (input.getString("type").substringAfter(':')) {
                "boolean" -> payload.putBoolean(key, value.toBoolean())
                "number_range" -> payload.putFloat(key, value.toFloat())
                else -> payload.putString(key, value)
            }
        }
        session.send(ServerboundCustomClickActionPacket(net.kyori.adventure.key.Key.key(action.getString("id")), payload.build()))
    }

    /** Plain text of a text component as NBT: a string, or a compound with `text` and `extra`. */
    private fun text(component: Any?): String = when (component) {
        is String -> component
        is NbtMap -> component.getString("text", "") + component.getList("extra", NbtType.COMPOUND, emptyList()).joinToString("") { text(it) }
        else -> ""
    }

    private fun name(item: ItemStack?): String? {
        if (item == null || item.amount <= 0) return null
        val components = item.dataComponentsPatch
        val named = components?.get(DataComponentTypes.ITEM_NAME) ?: components?.get(DataComponentTypes.CUSTOM_NAME)
        return named?.let { plain.serialize(it) } ?: "#${item.id}"
    }

    fun quit() {
        if (gone.count > 0) session.disconnect(Component.text("done"))
    }

    private fun emit(vararg fields: String) {
        out.println(fields.joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') })
    }
}
