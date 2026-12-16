@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.packets

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.Style
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerJoinEvent
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.WaypointSpec
import studio.sculk.effect.packets.PositionalWaypoints
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.item.item
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.BotEvent
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.SkipScenario
import studio.sculk.itest.harness.awaitValue
import studio.sculk.packet.Billboard
import studio.sculk.packet.BlockChange
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.ChatCommand
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.EntityValues
import studio.sculk.packet.PacketBlock
import studio.sculk.packet.PacketPriority
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.packet.packets
import studio.sculk.packet.ProfileTextures
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.presentation.Huds
import studio.sculk.presentation.PlayerHud
import studio.sculk.presentation.SidebarLine
import studio.sculk.presentation.SidebarSection
import studio.sculk.presentation.ToastKind
import studio.sculk.presentation.hud
import studio.sculk.presentation.packets.PacketBoards
import studio.sculk.presentation.packets.PacketTabLayout
import studio.sculk.presentation.packets.TabSlot
import studio.sculk.presentation.packets.PacketTabListEntries
import studio.sculk.presentation.packets.PacketToasts
import studio.sculk.scene.Anchor
import studio.sculk.scene.Scene
import studio.sculk.scene.Scenes
import studio.sculk.scene.Visibility
import studio.sculk.scene.packets.PacketSceneTexts
import studio.sculk.scene.scene
import studio.sculk.text.Text
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Sends, observes and guards packets over the backend the run installs, and checks what two test
 * clients receive: block changes, guards in order, rewritten metadata and commands, contained
 * failures, client blocks, virtual entities with their data, clicks and resends, per-viewer scene
 * text on one shared display, a waypoint at a place, a HUD whose sidebar, nametag and below-name
 * line are drawn with packets, and what follows a player through a world change and a death. Writes
 * `results.properties` and stops the server.
 */
class PacketsCheckPlugin : SculkPaperPlugin(), Listener {
    private val results = Scenarios()
    private val joined = ConcurrentHashMap<String, CompletableFuture<Player>>()
    private val commands = LinkedBlockingQueue<String>()

    override suspend fun start() {
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "packets-check") { check() } }, 20)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        future(event.player.name).complete(event.player)
    }

    @EventHandler
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        if (event.player.name == "SculkBot" && event.message.startsWith("/sculk")) {
            commands += event.message
            event.isCancelled = true
        }
    }

    private fun future(name: String): CompletableFuture<Player> = joined.computeIfAbsent(name) { CompletableFuture() }

    private fun check() {
        val expected = System.getProperty("sculk.itest.packets.backend", "PacketEvents")
        val scope = sculk.scope.child("packets-check")
        try {
            val found = packets(sculk)
            results.verdict("the-backend-is-found-by-name") {
                (found is SculkResult.Success && found.value.backend.startsWith(expected)) to "expected $expected, got $found"
            }
            val packets = found.getOrThrow()
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                future("SculkBot").get(30, TimeUnit.SECONDS)
                val player = settled("SculkBot")
                BotDriver("OtherBot", server.port).use { other ->
                    other.await("JOINED", 60)
                    future("OtherBot").get(30, TimeUnit.SECONDS)
                    val otherPlayer = settled("OtherBot")
                    val home = onPlayer(player) { player.location.clone() }
                    teleport(otherPlayer, home.clone().add(2.0, 0.0, 0.0))
                    Checks(packets, scope, bot, other, player, home).run()
                }
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("the-backend-is-found-by-name", "FAIL: ${failure::class.simpleName}: ${failure.message}")
            logger.log(java.util.logging.Level.SEVERE, "The packets check stopped early", failure)
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private inner class Checks(
        val packets: Packets,
        val scope: SculkScope,
        val bot: BotDriver,
        val other: BotDriver,
        val player: Player,
        val home: Location,
    ) {
        val world = WorldKey(home.world.key.asString())
        val gold = PacketBlock("minecraft:gold_block")
        val stone = PacketBlock("minecraft:stone")
        val me = player.uniqueId
        var goldId = ""

        fun at(dx: Int, dz: Int = 3) = BlockPosition(home.blockX + dx, home.blockY + 1, home.blockZ + dz)

        fun run() {
            blocks()
            guards()
            commands()
            clientBlocks()
            virtualEntities()
            sceneTexts()
            waypoints()
            boards()
            screens()
            ArrivalChecks(this@PacketsCheckPlugin, results, bot, player, home).run()
        }

        // ADR-0056: a toast is a hidden advancement completed and removed in one flush, so nothing is left on the server.
        private fun screens() {
            results.verdict("a-toast-reaches-its-player-and-leaves-no-advancement") {
                val toasts = PacketToasts(packets)
                if (!toasts.isAvailable) throw SkipScenario("${packets.backend} cannot send toasts")
                toasts.show(player, "Quest <quest>", item(Material.DIAMOND), ToastKind.GOAL, mapOf("quest" to "<red>done")).getOrThrow()
                val added = bot.await("ADVANCEMENT") { it.fields[0].startsWith("sculk:toast/") }
                val removed = bot.await("ADVANCEMENTGONE") { it.fields[0] == added.fields[0] }
                val leaked = other.sees("ADVANCEMENT", 1_000)
                val key = requireNotNull(NamespacedKey.fromString(added.fields[0]))
                val onServer = server.getAdvancement(key) != null ||
                    onPlayer(player) { server.advancementIterator().asSequence().any { it.key.namespace == "sculk" } }
                val ok = added.fields[1] == "true" && added.fields[2] == "Quest <red>done" && removed.fields[0] == added.fields[0] &&
                    !leaked && !onServer
                ok to "SculkBot saw $added then $removed; OtherBot saw one: $leaked; the server has it: $onServer"
            }
            results.verdict("a-per-viewer-tab-name-reaches-only-that-viewer") {
                if (!packets.canSend(PacketType.PLAYER_LIST_NAME)) throw SkipScenario("${packets.backend} cannot send list names")
                val entries = PacketTabListEntries(sculk, packets)
                val target = requireNotNull(server.getPlayerExact("OtherBot"))
                entries.name(player, target, Component.text("Rival")).getOrThrow()
                val seen = bot.await("TABNAME") { it.fields[0] == "${target.uniqueId}" }
                val leaked = other.sees("TABNAME", 1_000) { it.fields[1] == "Rival" }
                (seen.fields[1] == "Rival" && !leaked) to "SculkBot saw $seen; OtherBot saw the name: $leaked"
            }
        }

        // One shared display, a different text on each client: per-viewer text for everyone (ADR-0032).
        private fun sceneTexts() {
            val suffix = AtomicReference("")
            val placeholders = PlaceholderRegistry(scope)
            val renderedOn: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
            // As slow as a PlaceholderAPI expansion that queries a database: it must never hold a network thread.
            val nameTag = placeholders.audience("itest:greeted", Refresh.UntilInvalidated) {
                renderedOn += Thread.currentThread().name
                Thread.sleep(SLOW_PLACEHOLDER_MILLIS)
                (audience as? Player)?.name?.plus(suffix.get())
            }
            val scenes = Scenes(sculk, placeholders, Text.DEFAULT, PacketSceneTexts(sculk, packets, scope.resources))
            val spec = scene { text("hello", "Hello <itest_greeted>", perViewer = true) }
            var shown: Scene? = null
            var id = ""

            results.verdict("per-viewer-scene-text-for-everyone-is-one-entity-with-each-clients-own-text") {
                shown = scenes.spawn(spec, Anchor.at(home.clone().add(0.0, 2.0, -3.0)), Visibility.Everyone).getOrThrow()
                val mine = bot.await("ENTITYDATA") { event -> event.fields.any { it == "23=text:Hello SculkBot" } }
                val theirs = other.await("ENTITYDATA") { event -> event.fields.any { it == "23=text:Hello OtherBot" } }
                id = mine.fields[0]
                (mine.fields[0] == theirs.fields[0]) to "SculkBot's text is on entity ${mine.fields[0]}, OtherBot's on ${theirs.fields[0]}"
            }

            results.verdict("a-placeholder-change-rewrites-each-clients-scene-text") {
                suffix.set("!")
                nameTag.invalidate()
                bot.await("ENTITYDATA") { event -> event.fields[0] == id && "23=text:Hello SculkBot!" in event.fields }
                other.await("ENTITYDATA") { event -> event.fields[0] == id && "23=text:Hello OtherBot!" in event.fields }
                requireNotNull(shown) { "no scene was shown" }.close()
                bot.await("ENTITYGONE") { it.fields[0] == id }
                true to "rewritten"
            }

            results.verdict("a-slow-scene-text-placeholder-never-runs-on-a-network-thread") {
                val network = renderedOn.filter { it.contains("netty", ignoreCase = true) || it.contains("epoll", ignoreCase = true) }
                (renderedOn.isNotEmpty() && network.isEmpty()) to "rendered on $renderedOn"
            }
        }

        private fun waypoints() {
            results.verdict("a-positional-waypoint-reaches-its-viewer-in-range-and-leaves-on-close") {
                val waypoints = PositionalWaypoints(packets, scope)
                val placed = waypoints.show(home.clone().add(40.0, 0.0, 0.0), WaypointSpec(), emptyList())
                if (placed is SculkFailure && !server.minecraftVersion.startsWith("2")) {
                    throw SkipScenario("Minecraft ${server.minecraftVersion} has no waypoints: ${placed.describe()}")
                }
                placed.getOrThrow().close()
                val spot = home.clone().add(40.0, 0.0, 0.0)
                val block = "${spot.blockX},${spot.blockY},${spot.blockZ}"
                val waypoint = waypoints.show(spot, WaypointSpec(color = Color.fromRGB(0x55ff55), range = 100.0), listOf(me)).getOrThrow()
                val id = "${waypoint.id}"
                val tracked = bot.await("WAYPOINT") { it.fields[1] == id && it.fields[0] == "TRACK" }
                val leaked = other.sees("WAYPOINT", 1_500) { it.fields[1] == id }
                waypoint.close()
                bot.await("WAYPOINT") { it.fields[1] == id && it.fields[0] == "UNTRACK" }
                (tracked.fields[3] == "55ff55" && tracked.fields[4] == block && !leaked) to
                    "SculkBot got ${tracked.fields}, expected at $block; OtherBot saw it: $leaked"
            }
        }

        // The point is Folia, which has no scoreboards: a packet HUD per viewer, with names everyone sees.
        private fun boards() {
            val coins = AtomicInteger(10)
            val placeholders = PlaceholderRegistry(scope)
            val coinsTag = placeholders.global("itest:coins", Refresh.UntilInvalidated) { coins.get() }
            // A relational placeholder: what the viewer is to the nametag's player.
            val stance = AtomicReference("enemy")
            val stanceTag = placeholders.relational("itest:stance", Refresh.UntilInvalidated) {
                if (viewerId == targetId) "self" else stance.get()
            }
            val plugin = this@PacketsCheckPlugin
            val huds = Huds(sculk, placeholders, Text.DEFAULT, PacketBoards(plugin, packets, scope.resources))
            val layout = hud {
                sidebar("Sculk", "Coins <itest_coins>", "Static line")
                nametag(prefix = "[<itest_coins>]", suffix = "<itest_stance>")
                belowName("Coins <itest_coins>")
            }
            var shown: PlayerHud? = null

            results.verdict("packet-boards-show-the-sidebar-to-its-player-and-each-viewer-their-own-nametag") {
                check(huds.sidebarAvailable) { "a Huds with packet boards says it cannot draw a sidebar" }
                shown = huds.show(player, layout).getOrThrow()
                bot.await("SIDEBAR") { it.fields == listOf("Sculk", "Coins 10|Static line") }
                bot.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "[10]", "self") }
                bot.awaitState("BELOWNAME", "SculkBot") { it.fields == listOf("SculkBot", "Coins 10") }
                other.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "[10]", "enemy") }
                other.awaitState("BELOWNAME", "SculkBot") { it.fields == listOf("SculkBot", "Coins 10") }
                val leaked = other.sees("SIDEBAR", 1_500) { it.fields[0] == "Sculk" }
                (!leaked) to "OtherBot saw SculkBot's sidebar"
            }

            results.verdict("a-placeholder-change-redraws-the-packet-boards") {
                coins.set(11)
                coinsTag.invalidate()
                bot.await("SIDEBAR") { it.fields == listOf("Sculk", "Coins 11|Static line") }
                other.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "[11]", "enemy") }
                other.awaitState("BELOWNAME", "SculkBot") { it.fields == listOf("SculkBot", "Coins 11") }
                true to "redrawn"
            }

            results.verdict("a-relational-change-redraws-the-nametag-only-for-the-viewers-it-changed-for") {
                // The coins change also redrew SculkBot's own nametag; only what follows counts.
                bot.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "[11]", "self") }
                bot.skipPending()
                stance.set("ally")
                stanceTag.invalidate()
                other.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "[11]", "ally") }
                val mine = bot.sees("NAMETAG", 1_500) { it.fields[0] == "SculkBot" }
                (!mine) to "SculkBot's own nametag was sent again though it did not change"
            }

            results.verdict("sidebar-sections-stack-on-the-packet-sidebar") {
                val top = huds.section(SidebarSection("itest-top", listOf("Top <itest_coins>"), priority = 1))
                bot.await("SIDEBAR") { it.fields == listOf("Sculk", "Top 11|Coins 11|Static line") }
                top.close()
                bot.await("SIDEBAR") { it.fields == listOf("Sculk", "Coins 11|Static line") }
                true to "stacked, then removed"
            }

            results.verdict("packet-sidebar-numbers-show-fixed-text-and-styled-scores") {
                val stats = hud {
                    sidebar(
                        "Stats",
                        listOf(SidebarLine("Kills", "<itest_coins>"), SidebarLine("Rank")),
                        numberStyle = Style.style(NamedTextColor.GOLD),
                    )
                }
                huds.show(player, stats).getOrThrow()
                val numbers = try {
                    bot.await("SIDEBAR") { it.fields == listOf("Stats", "Kills|Rank") }
                    bot.await("SIDEBARNUMBERS") { it.fields == listOf("STYLED:gold", "11|1") }
                } finally {
                    // The checks after this one need the first layout back, whatever happened here.
                    shown = huds.show(player, layout).getOrThrow()
                }
                bot.await("SIDEBAR") { it.fields == listOf("Sculk", "Coins 11|Static line") }
                true to "the client drew ${numbers.fields}"
            }

            results.verdict("a-fixed-tab-layout-with-skins-and-latency-reaches-only-its-viewer") {
                val tab = PacketTabLayout(packets)
                val last = PacketTabLayout.slot(PacketTabLayout.COLUMNS - 1, PacketTabLayout.ROWS - 1)
                tab.show(player.uniqueId, mapOf(0 to TabSlot(Component.text("First"), latency = 150), last to TabSlot(Component.text("Last"))))
                bot.await("TABNAME") { it.fields[1] == "Last" }
                val listed = bot.count("PLAYERINFO") { it.fields[1].startsWith("!") && it.fields[2] == "true" }
                val latency = bot.count("TABLATENCY") { it.fields[1] == "150" }
                val skin = ProfileTextures(SKIN)
                tab.show(player.uniqueId, mapOf(0 to TabSlot(Component.text("First"), skin, latency = 150), last to TabSlot(Component.text("Last"))))
                val reskinned = bot.await("PLAYERINFO") { it.fields[3] == SKIN }
                tab.hide(player.uniqueId)
                bot.await("PLAYERINFOGONE")
                val leaked = other.sees("TABNAME", 1_500) { it.fields[1] == "Last" }
                (listed >= PacketTabLayout.SLOTS && latency >= 1 && !leaked) to
                    "listed entries $listed, latency updates $latency, skin on ${reskinned.fields[1]}, OtherBot saw it: $leaked"
            }

            results.verdict("closing-the-hud-removes-the-packet-boards-from-every-client") {
                requireNotNull(shown) { "no HUD was shown" }.close()
                bot.await("SIDEBAR") { it.fields[0].isEmpty() }
                bot.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "", "") }
                other.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "", "") }
                other.awaitState("BELOWNAME", "SculkBot") { it.fields == listOf("SculkBot", "") }
                true to "removed"
            }
        }

        private fun blocks() {
            results.verdict("a-sent-block-change-reaches-the-client") {
                val reference = at(0)
                onPlayer(player) { player.sendBlockChange(location(reference), server.createBlockData(Material.GOLD_BLOCK)) }
                goldId = block(bot, reference).fields[3]
                val target = at(1)
                packets.send(me, BlockChange(target, gold)).getOrThrow()
                val got = block(bot, target).fields[3]
                val leaked = other.sees("BLOCK", 1_500) { at(it) == target }
                (got == goldId && !leaked) to "Paper's gold is $goldId, the backend sent $got, OtherBot saw it: $leaked"
            }
        }

        private fun guards() {
            results.verdict("a-guard-cancels-an-outbound-packet-for-one-viewer") {
                val target = at(2)
                val guard = packets.guard(PacketType.BLOCK_CHANGE) { if (it.viewer == me && it.packet.position == target) it.cancelled = true }
                setReal(target, Material.DIAMOND_BLOCK)
                val theirs = block(other, target)
                val mine = bot.sees("BLOCK", 1_500) { at(it) == target }
                guard.close()
                setReal(target, Material.AIR)
                (!mine) to "SculkBot still saw the update; OtherBot saw ${theirs.fields}"
            }

            results.verdict("guards-run-in-priority-order-and-observers-see-the-outcome") {
                val target = at(3)
                val seen = CopyOnWriteArrayList<String>()
                val handles = listOf(
                    packets.guard(PacketType.BLOCK_CHANGE, PacketPriority.HIGH) {
                        if (it.packet.position == target) seen += "high:${it.packet.block.state}"
                    },
                    packets.guard(PacketType.BLOCK_CHANGE, PacketPriority.LOW) {
                        if (it.packet.position == target) {
                            seen += "low"
                            it.packet = BlockChange(target, gold)
                        }
                    },
                    packets.observe(PacketType.BLOCK_CHANGE) { if (it.packet.position == target) seen += "observer:${it.packet.block.state}" },
                )
                packets.send(me, BlockChange(target, stone)).getOrThrow()
                val got = block(bot, target).fields[3]
                handles.forEach { it.close() }
                val order = listOf("low", "high:minecraft:gold_block", "observer:minecraft:gold_block")
                (seen == order && got == goldId) to "handlers ran $seen, the client got $got"
            }

            results.verdict("a-guard-rewrites-a-real-entitys-metadata-for-one-viewer") {
                val spot = home.clone().add(-2.0, 0.0, 3.0)
                val stand = onRegion(spot) { spot.world.spawn(spot, ArmorStand::class.java) { it.setGravity(false) } }
                // Folia checks even the id on the owning region.
                val id = onRegion(spot) { stand.entityId }
                bot.await("ENTITY") { it.fields[0] == "$id" }
                other.await("ENTITY") { it.fields[0] == "$id" }
                val guard = packets.guard(PacketType.ENTITY_METADATA) { event ->
                    if (event.viewer == me && event.packet.entityId == id && event.packet.values.has(EntityField.CUSTOM_NAME)) {
                        event.packet = event.packet.copy(values = event.packet.values.with(EntityField.CUSTOM_NAME, Component.text("Secret")))
                    }
                }
                onRegion(spot) { stand.customName(Component.text("Public")) }
                val mine = bot.await("ENTITYDATA") { it.fields[0] == "$id" && it.fields.any { field -> field.startsWith("2=") } }
                val theirs = other.await("ENTITYDATA") { it.fields[0] == "$id" && it.fields.any { field -> field.startsWith("2=") } }
                guard.close()
                onRegion(spot) { stand.remove() }
                ("2=name:Secret" in mine.fields && "2=name:Public" in theirs.fields) to "SculkBot got ${mine.fields}, OtherBot ${theirs.fields}"
            }

            results.verdict("a-failing-guard-is-contained-and-detached") {
                val target = at(4)
                val guard = packets.guard(PacketType.BLOCK_CHANGE, maxFailures = 2) { if (it.packet.position == target) error("deliberately broken") }
                repeat(3) { packets.send(me, BlockChange(target, if (it % 2 == 0) gold else stone)).getOrThrow() }
                var arrived = 0
                bot.sees("BLOCK", 2_000) {
                    if (at(it) == target) arrived++
                    false
                }
                (arrived == 3 && !guard.isActive) to "$arrived of 3 arrived, guard still active: ${guard.isActive}"
            }
        }

        private fun commands() {
            results.verdict("an-inbound-command-is-rewritten-or-cancelled") {
                val guard = packets.guard(PacketType.CHAT_COMMAND) { event ->
                    if (event.viewer != me) return@guard
                    when (event.packet.command) {
                        "sculkping" -> event.packet = ChatCommand("sculkpong")
                        "sculkblock" -> event.cancelled = true
                    }
                }
                commands.clear()
                bot.command("sculkping")
                val first = commands.poll(10, TimeUnit.SECONDS)
                bot.command("sculkblock")
                bot.command("sculkafter")
                val second = commands.poll(10, TimeUnit.SECONDS)
                guard.close()
                (first == "/sculkpong" && second == "/sculkafter") to "the server ran $first, then $second"
            }
        }

        private fun clientBlocks() {
            results.verdict("a-client-block-survives-a-server-update") {
                val blocks = packets.blocks(scope)
                val target = at(5)
                blocks.set(me, world, target, gold)
                val shown = block(bot, target).fields[3]
                setReal(target, Material.DIAMOND_BLOCK)
                val theirs = block(other, target).fields[3]
                val kept = block(bot, target).fields[3]
                blocks.clear(me, world, target)
                val restored = block(bot, target).fields[3]
                blocks.close()
                setReal(target, Material.AIR)
                (shown == goldId && kept == goldId && theirs != goldId && restored == theirs) to
                    "SculkBot saw $shown, kept $kept, then $restored; OtherBot saw $theirs"
            }
        }

        private fun virtualEntities() {
            val entities = packets.entities(scope)
            val start = EntityPosition(home.x, home.y, home.z + 2.0)
            val stand = entities.spawn("minecraft:armor_stand", world, start, viewers = listOf(me))
            val id = "${stand.entityId}"

            results.verdict("a-virtual-entity-reaches-only-its-viewers") {
                val mine = bot.await("ENTITY") { it.fields[0] == id }
                val leaked = other.sees("ENTITY", 1_500) { it.fields[0] == id }
                (mine.fields[1] == "ARMOR_STAND" && !leaked) to "SculkBot saw ${mine.fields}, OtherBot saw it: $leaked"
            }

            results.verdict("virtual-entity-updates-and-moves-reach-the-client") {
                stand.update(
                    EntityValues.of {
                        set(EntityField.CUSTOM_NAME, Component.text("Hello"))
                        set(EntityField.CUSTOM_NAME_VISIBLE, true)
                    },
                )
                val data = bot.await("ENTITYDATA") { it.fields[0] == id && it.fields.any { field -> field.startsWith("2=") } }
                val to = EntityPosition(home.x + 1.0, home.y, home.z + 2.0)
                stand.move(to)
                val moved = awaitMoved(id, to.x)
                ("2=name:Hello" in data.fields && "3=bool:true" in data.fields && moved) to "data ${data.fields}, moved to ${to.x}: $moved"
            }

            results.verdict("a-virtual-text-display-shows-its-text") {
                val values = EntityValues.of {
                    set(EntityField.TEXT, Component.text("Sculk"))
                    set(EntityField.BILLBOARD, Billboard.CENTER)
                }
                val display = entities.spawn("minecraft:text_display", world, EntityPosition(home.x, home.y + 2.0, home.z + 2.0), values, listOf(me))
                val data = bot.await("ENTITYDATA") { it.fields[0] == "${display.entityId}" }
                display.close()
                ("23=text:Sculk" in data.fields && "15=byte:3" in data.fields) to "the client got ${data.fields}"
            }

            results.verdict("clicking-a-virtual-entity-runs-on-the-players-thread") {
                val clicked = CompletableFuture<String>()
                stand.onClick { click -> clicked.complete("${click.action} owned=${server.isOwnedByCurrentRegion(player)}") }
                bot.interact(stand.entityId)
                val outcome = clicked.get(10, TimeUnit.SECONDS)
                // The bot clicks at a point on the entity, as a vanilla client does first.
                (outcome == "INTERACT_AT owned=true") to outcome
            }

            results.verdict("virtual-entities-and-client-blocks-return-after-a-far-teleport") {
                val blocks = packets.blocks(scope)
                // Above the entity, so both return with one chunk.
                val target = BlockPosition(floor(stand.position.x).toInt(), home.blockY + 3, floor(stand.position.z).toInt())
                blocks.set(me, world, target, gold)
                block(bot, target)
                teleport(player, home.clone().add(2_000.0, 0.0, 0.0))
                Thread.sleep(2_000)
                bot.skipPending()
                teleport(player, home)
                // Both share a chunk, and the engine resends a chunk's client blocks before its entities.
                val again = bot.await("BLOCK", 30) { at(it) == target }.fields[3]
                val entity = bot.sees("ENTITY", 10_000) { it.fields[0] == id }
                blocks.close()
                (entity && again == goldId) to "the entity came back: $entity, the block as $again"
            }

            results.verdict("hiding-and-closing-destroy-on-the-client") {
                stand.show(otherId())
                other.await("ENTITY") { it.fields[0] == id }
                stand.hide(me)
                bot.await("ENTITYGONE") { it.fields[0] == id }
                entities.close()
                other.await("ENTITYGONE") { it.fields[0] == id }
                (stand.isClosed && entities.all.isEmpty()) to "closed: ${stand.isClosed}, left: ${entities.all.size}"
            }
        }

        private fun otherId() = requireNotNull(server.getPlayerExact("OtherBot")).uniqueId

        // ProtocolLib cannot build a teleport, so there the entity spawns again at its new place.
        private fun awaitMoved(id: String, x: Double): Boolean = if (PacketType.TELEPORT_ENTITY in packets.types) {
            bot.sees("ENTITYMOVE", 5_000) { event -> event.fields[0] == id && abs(event.fields[1].toDouble() - x) < 0.01 }
        } else {
            bot.sees("ENTITY", 5_000) { event -> event.fields[0] == id && abs(event.fields[2].toDouble() - x) < 0.01 }
        }

        private fun setReal(at: BlockPosition, material: Material) {
            val location = location(at)
            onRegion(location) { location.block.type = material }
        }

        private fun location(at: BlockPosition) = Location(home.world, at.x.toDouble(), at.y.toDouble(), at.z.toDouble())
    }

    private fun block(bot: BotDriver, target: BlockPosition): BotEvent = bot.await("BLOCK", 10) { at(it) == target }

    private fun at(event: BotEvent): BlockPosition = BlockPosition(event.fields[0].toInt(), event.fields[1].toInt(), event.fields[2].toInt())

    internal fun teleport(player: Player, to: Location) {
        onPlayer(player) {
            player.allowFlight = true
            player.isFlying = true
            player.teleportAsync(to)
        }.get(30, TimeUnit.SECONDS)
    }

    // Paper 26.1.2 replaces a player's entity just after joining, retiring tasks on the first one.
    private fun settled(name: String): Player = checkNotNull(
        awaitValue(60.seconds, 250.milliseconds) {
            server.getPlayerExact(name)?.takeIf { player ->
                runCatching {
                    onPlayer(player) {
                        player.isInvulnerable = true
                        player.isCollidable = false
                    }
                }.isSuccess
            }
        },
    ) { "$name never settled in the world" }

    internal fun <T> onPlayer(player: Player, action: () -> T): T {
        val result = CompletableFuture<T>()
        val scheduled = player.scheduler.run(this, { runCatching(action).fold(result::complete, result::completeExceptionally) }, {
            result.completeExceptionally(IllegalStateException("${player.name} was removed before the task ran"))
        })
        if (scheduled == null) error("${player.name} is not in the world")
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun <T> onRegion(location: Location, action: () -> T): T {
        val result = CompletableFuture<T>()
        Bukkit.getRegionScheduler().run(this, location) { runCatching(action).fold(result::complete, result::completeExceptionally) }
        return result.get(10, TimeUnit.SECONDS)
    }
}

// Long enough that a render on a network thread would visibly stall it.
private const val SLOW_PLACEHOLDER_MILLIS = 150L

// A skin's textures property as Mojang encodes it; the client fetches nothing until it draws the head.
private const val SKIN = "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvc2N1bGsifX19"
