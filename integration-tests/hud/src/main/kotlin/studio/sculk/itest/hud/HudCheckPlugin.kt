@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.itest.hud

import studio.sculk.paper.Sculk
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.Style
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Scoreboard
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.item.WrittenBook
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.awaitValue
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.presentation.Huds
import studio.sculk.presentation.Books
import studio.sculk.presentation.TabListEntries
import studio.sculk.presentation.SidebarLine
import studio.sculk.presentation.SidebarSection
import studio.sculk.presentation.hud
import studio.sculk.presentation.hudRules
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/**
 * Shows a HUD to the test client and checks what it sees: every surface, a placeholder change, the
 * sidebar and nametag yielding to another plugin's board and team, titles, and closing. Writes `results.properties` and stops the
 * server.
 */
class HudCheckPlugin : SculkPaperPlugin(), Listener {
    private val results = Scenarios()
    private val joined = CompletableFuture<Player>()

    @Volatile private var coins = 10

    // What the shutdown checks need, set once the HUD they take down is showing; stop() finishes the run.
    @Volatile private var teardown: Teardown? = null

    private class Teardown(val bot: BotDriver, val scope: ResourceScope, val sidebar: Boolean)

    override suspend fun start() {
        val placeholders = PlaceholderRegistry(sculk.scope)
        val coinsTag = placeholders.global("itest:coins", Refresh.UntilInvalidated) { coins }
        val huds = Huds(sculk, placeholders)
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "hud-check") { check(huds, coinsTag::invalidate) } }, 20)
    }

    // Runs inside onDisable at shutdown, with the plugin already disabled: Folia and Canvas refuse its tasks, so this is
    // the teardown a server stop gives a HUD. The results are written here, while the client is still connected.
    override fun stop() {
        val state = teardown ?: return
        try {
            state.scope.close()
            results.verdict("shutdown-removes-the-hud") {
                state.bot.await("BOSSBAR", 10) { it.fields[1] == "REMOVE" }
                true to "removed"
            }
            if (state.sidebar) {
                results.verdict("shutdown-leaves-no-name-teams-on-the-main-board") {
                    val main = Bukkit.getScoreboardManager().mainScoreboard
                    val left = main.teams.map { it.name }.filter { it.startsWith("sculk_name_") } + listOfNotNull(main.getObjective("sculk_below")?.name)
                    left.isEmpty() to "left $left, which the server saves"
                }
            } else {
                results["shutdown-leaves-no-name-teams-on-the-main-board"] = "SKIP: Folia has no scoreboards"
            }
        } finally {
            write()
            state.bot.close()
        }
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        joined.complete(event.player)
    }

    private fun check(huds: Huds, changed: () -> Unit) {
        val bot = try {
            BotDriver("SculkBot", server.port)
        } catch (failure: Throwable) {
            results["surfaces-show"] = "FAIL: ${failure::class.simpleName}: ${failure.message}"
            finish(null)
            return
        }
        try {
            bot.let { bot ->
                bot.await("JOINED", 60)
                val player = joined.get(30, TimeUnit.SECONDS)
                val sidebar = huds.sidebarAvailable
                val layout = hud {
                    actionBar("Coins <itest_coins>")
                    bar("event", "Event <itest_coins>", progress = { 0.5f })
                    tabList("Header <itest_coins>", "Footer")
                    if (sidebar) {
                        sidebar("Sculk", "Coins <itest_coins>", "Static line")
                        nametag(prefix = "[<itest_coins>]", suffix = "*")
                        belowName("Coins <itest_coins>")
                    }
                }
                lateinit var shown: studio.sculk.presentation.PlayerHud
                results.verdict("surfaces-show") {
                    if (!sidebar) {
                        val refused = huds.show(player, hud { sidebar("Sculk", "Line") })
                        check(refused is SculkFailure.UnsupportedCapability) { "a sidebar on this server gave $refused" }
                        val noNames = huds.show(player, hud { nametag("x") })
                        check(noNames is SculkFailure.UnsupportedCapability) { "a nametag on this server gave $noNames" }
                    }
                    shown = huds.show(player, layout).getOrThrow()
                    bot.await("ACTIONBAR") { it.fields[0] == "Coins 10" }
                    bot.await("BOSSBAR") { it.fields[1] == "ADD" && it.fields[2] == "Event 10" && it.fields[3] == "0.5" }
                    bot.await("TAB") { it.fields[0] == "Header 10" && it.fields[1] == "Footer" }
                    if (sidebar) {
                        bot.await("SIDEBAR") { it.fields[0] == "Sculk" && it.fields[1] == "Coins 10|Static line" }
                        bot.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "[10]", "*") }
                        bot.awaitState("BELOWNAME", "SculkBot") { it.fields == listOf("SculkBot", "Coins 10") }
                    }
                    true to (if (sidebar) "all six" else "three; no scoreboards")
                }
                results.verdict("a-change-redraws-what-used-it") {
                    coins = 11
                    changed()
                    bot.await("BOSSBAR") { it.fields[1] == "UPDATE_TITLE" && it.fields[2] == "Event 11" }
                    bot.await("TAB") { it.fields[0] == "Header 11" }
                    if (sidebar) {
                        bot.await("SIDEBAR") { it.fields[1] == "Coins 11|Static line" }
                        bot.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "[11]", "*") }
                        bot.awaitState("BELOWNAME", "SculkBot") { it.fields == listOf("SculkBot", "Coins 11") }
                    }
                    true to "redrawn"
                }
                if (sidebar) {
                    results.verdict("sidebar-sections-stack-by-priority-around-the-layouts-lines") {
                        val top = huds.section(SidebarSection("itest-top", listOf("Top <itest_coins>"), priority = 1))
                        val bottom = huds.section(SidebarSection("itest-bottom", listOf("Bottom"), priority = -1))
                        bot.await("SIDEBAR") { it.fields[1] == "Top 11|Coins 11|Static line|Bottom" }
                        top.close()
                        bot.await("SIDEBAR") { it.fields[1] == "Coins 11|Static line|Bottom" }
                        bottom.close()
                        bot.await("SIDEBAR") { it.fields[1] == "Coins 11|Static line" }
                        true to "stacked, then removed one by one"
                    }
                } else {
                    results["sidebar-sections-stack-by-priority-around-the-layouts-lines"] = "SKIP: Folia has no scoreboards"
                }
                if (sidebar) {
                    results.verdict("sidebar-numbers-show-fixed-text-and-styled-scores") {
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
                        bot.await("SIDEBARNUMBERS") { it.fields == listOf("BLANK", "|") }
                        true to "the client drew ${numbers.fields}, then the blank numbers again"
                    }
                } else {
                    results["sidebar-numbers-show-fixed-text-and-styled-scores"] = "SKIP: Folia has no scoreboards"
                }
                if (sidebar) {
                    results.verdict("nametag-yields-to-another-team") {
                        onGlobal { Bukkit.getScoreboardManager().mainScoreboard.registerNewTeam("foreign").addEntry(player.name) }
                        coins = 12
                        changed()
                        val tookIt = bot.sees("NAMETAG", 2_500) { it.fields[1] == "[12]" }
                        onGlobal { Bukkit.getScoreboardManager().mainScoreboard.getTeam("foreign")?.unregister() }
                        val after = bot.await("NAMETAG") { it.fields[1] == "[12]" }
                        (!tookIt) to "took the player from another team: $tookIt, then $after"
                    }
                } else {
                    results["nametag-yields-to-another-team"] = "SKIP: Folia has no scoreboards"
                }
                if (sidebar) {
                    results.verdict("sidebar-yields-to-another-board") {
                        shown.close()
                        bot.await("SIDEBAR") { it.fields[0].isEmpty() }
                        val foreign = onGlobal { foreignBoard() }
                        onPlayer(player) { player.scoreboard = foreign }
                        bot.await("SIDEBAR") { it.fields[0] == "Foreign" }
                        shown = huds.show(player, layout).getOrThrow()
                        val tookIt = bot.sees("SIDEBAR", 2_500) { it.fields[0] == "Sculk" }
                        onPlayer(player) { player.scoreboard = Bukkit.getScoreboardManager().mainScoreboard }
                        val after = bot.await("SIDEBAR") { it.fields[0] == "Sculk" }
                        (!tookIt) to "took the foreign board: $tookIt, then $after"
                    }
                } else {
                    results["sidebar-yields-to-another-board"] = "SKIP: Folia has no scoreboards"
                }
                results.verdict("titles-render-placeholders") {
                    huds.title(player, "Round <itest_coins>", "Good luck")
                    bot.await("TITLE") { it.fields[0] == "Round $coins" && it.fields[1] == "Good luck" }
                    huds.clearTitle(player)
                    bot.await("TITLECLEARED")
                    true to "shown and cleared"
                }
                screens(player, bot)
                results.verdict("closing-removes-everything") {
                    shown.close()
                    bot.await("BOSSBAR") { it.fields[1] == "REMOVE" }
                    bot.await("TAB") { it.fields[0].isEmpty() && it.fields[1].isEmpty() }
                    if (sidebar) {
                        bot.await("SIDEBAR") { it.fields[0].isEmpty() }
                        bot.awaitState("NAMETAG", "SculkBot") { it.fields == listOf("SculkBot", "", "") }
                        bot.awaitState("BELOWNAME", "SculkBot") { it.fields == listOf("SculkBot", "") }
                    }
                    true to "removed"
                }
                results.verdict("a-default-hud-shows-to-everyone-and-each-joining-player") {
                    val handle = huds.default(hud { bar("welcome", "Welcome <itest_coins>", progress = { 1f }) }).getOrThrow()
                    try {
                        bot.await("BOSSBAR") { it.fields[1] == "ADD" && it.fields[2].startsWith("Welcome") }
                        BotDriver("Joiner", server.port).use { joiner ->
                            joiner.await("JOINED", 60)
                            joiner.await("BOSSBAR") { it.fields[1] == "ADD" && it.fields[2].startsWith("Welcome") }
                        }
                    } finally {
                        handle.close()
                    }
                    bot.await("BOSSBAR") { it.fields[1] == "REMOVE" }
                    true to "shown to the online player and to one who joined, and removed with its handle"
                }
                results.verdict("hud-rules-follow-permissions-and-a-hidden-hud-stays-hidden") {
                    val everyone = hud { bar("ruled", "Everyone", progress = { 1f }) }
                    val staff = hud { bar("ruled", "Staff", progress = { 1f }) }
                    val world = onPlayerThread(player) { player.world.name }
                    val rules = hudRules {
                        rule(everyone) { world(world) }
                        rule(staff, priority = 10) { permission("itest.hud.staff") }
                    }
                    val handle = huds.rules(rules, recheckTicks = 5).getOrThrow()
                    val attachment = onPlayerThread(player) { player.addAttachment(this@HudCheckPlugin) }
                    try {
                        bot.await("BOSSBAR") { it.fields[1] == "ADD" && it.fields[2] == "Everyone" }
                        onPlayerThread(player) { attachment.setPermission("itest.hud.staff", true) }
                        bot.await("BOSSBAR") { it.fields[1] == "ADD" && it.fields[2] == "Staff" }
                        huds.hide(player)
                        bot.await("BOSSBAR") { it.fields[1] == "REMOVE" }
                        val stayedHidden = !bot.sees("BOSSBAR", 1_000) { it.fields[1] == "ADD" }
                        huds.unhide(player)
                        bot.await("BOSSBAR") { it.fields[1] == "ADD" && it.fields[2] == "Staff" }
                        stayedHidden to "a recheck showed the hidden HUD again: ${!stayedHidden}"
                    } finally {
                        handle.close()
                        onPlayerThread(player) { attachment.remove() }
                    }
                }
                if (sidebar) {
                    results.verdict("a-new-huds-sweeps-stale-name-teams") {
                        onGlobal {
                            val main = Bukkit.getScoreboardManager().mainScoreboard
                            main.registerNewTeam("sculk_name_GhostOfARestart").addEntry("GhostOfARestart")
                            main.registerNewTeam("sculk_other").addEntry("Someone")
                        }
                        Huds(Sculk.attach(this@HudCheckPlugin).also { sculk.scope.resources.onClose(it::close) })
                        val left = onGlobal {
                            val main = Bukkit.getScoreboardManager().mainScoreboard
                            listOf("sculk_name_GhostOfARestart", "sculk_other").filter { main.getTeam(it) != null }
                        }
                        onGlobal { Bukkit.getScoreboardManager().mainScoreboard.getTeam("sculk_other")?.unregister() }
                        (left == listOf("sculk_other")) to "teams left after the sweep: $left"
                    }
                } else {
                    results["a-new-huds-sweeps-stale-name-teams"] = "SKIP: Folia has no scoreboards"
                }
                // A HUD left showing for the server stop to take down, in stop().
                val owner = Sculk.attach(this@HudCheckPlugin).also { sculk.scope.resources.onClose(it::close) }
                val scope = owner.scope.resources
                val last = Huds(owner)
                last.show(
                    player,
                    hud {
                        bar("shutdown", "Shutdown", progress = { 1f })
                        if (sidebar) {
                            sidebar("Shutdown", "Line")
                            nametag(prefix = "[S]")
                            belowName("Below")
                        }
                    },
                ).getOrThrow()
                bot.await("BOSSBAR") { it.fields[1] == "ADD" && it.fields[2] == "Shutdown" }
                if (sidebar) bot.awaitState("NAMETAG", "SculkBot") { it.fields[1] == "[S]" }
                teardown = Teardown(bot, scope, sidebar)
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("surfaces-show", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        finish(bot)
    }

    // Without a HUD left for the stop, the results are complete now; otherwise stop() completes and writes them.
    // Paper's own player-list and book APIs, which every anchor from 1.21.4 has.
    private fun screens(player: Player, bot: BotDriver) {
        val entries = TabListEntries(sculk)
        results.verdict("tab-list-names-and-order-reach-the-client") {
            entries.name(player, Component.text("VIP SculkBot"))
            entries.order(player, 7)
            val name = bot.await("TABNAME") { it.fields[0] == "${player.uniqueId}" && it.fields[1].isNotEmpty() }
            val order = bot.await("TABORDER") { it.fields[0] == "${player.uniqueId}" && it.fields[1] != "0" }
            entries.name(player, null)
            bot.await("TABNAME") { it.fields[0] == "${player.uniqueId}" && it.fields[1].isEmpty() }
            (name.fields[1] == "VIP SculkBot" && order.fields[1] == "7") to "saw $name and $order"
        }
        results.verdict("a-player-unlisted-for-one-viewer-leaves-only-that-tab-list") {
            BotDriver("Hidden", server.port).use { hidden ->
                hidden.await("JOINED", 60)
                // The client reports the join before the server lists the player, so wait for the server too.
                val target = checkNotNull(awaitValue(20.seconds) { server.getPlayerExact("Hidden") }) { "Hidden never joined" }
                entries.listed(player, target, false)
                val gone = bot.await("TABLISTED") { it.fields[0] == "${target.uniqueId}" && it.fields[1] == "false" }
                val selfUnlisted = hidden.sees("TABLISTED", 1_000) { it.fields[1] == "false" }
                entries.listed(player, target, true)
                bot.await("TABLISTED") { it.fields[0] == "${target.uniqueId}" && it.fields[1] == "true" }
                !selfUnlisted to "SculkBot saw $gone; Hidden saw someone unlisted: $selfUnlisted"
            }
        }
        results.verdict("a-book-opens-without-being-given") {
            val books = Books(sculk)
            books.show(player, "Rules", listOf("Hello <name>", "Page two"), mapOf("name" to "<b>SculkBot")).getOrThrow()
            val opened = bot.await("OPENBOOK")
            val tooBig = books.show(player, "Big", listOf("<v>"), mapOf("v" to "x".repeat(WrittenBook.MAX_PAGE_JSON)))
            val kept = CompletableFuture<Boolean>()
            onPlayer(player) { kept.complete(player.inventory.contents.any { it?.type == Material.WRITTEN_BOOK }) }
            val given = kept.get(10, TimeUnit.SECONDS)
            (opened.fields.drop(1) == listOf("Rules", "2") && tooBig is SculkFailure.InvalidInput && !given) to
                "saw $opened; an oversized book gave $tooBig; the player holds a book: $given"
        }
    }

    private fun finish(bot: BotDriver?) {
        if (teardown == null) {
            results["shutdown-removes-the-hud"] = "FAIL: the check never left a HUD showing"
            write()
            bot?.close()
        }
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private fun write() = results.write(File(dataFolder, "results.properties"))

    // Another plugin's board with its own sidebar; Canvas wants scoreboard writes on the global tick.
    private fun foreignBoard(): Scoreboard = Bukkit.getScoreboardManager().newScoreboard.also { board ->
        board.registerNewObjective("foreign", Criteria.DUMMY, Component.text("Foreign")).apply {
            setDisplaySlot(DisplaySlot.SIDEBAR)
            getScore("x").score = 1
        }
    }

    private fun <T> onGlobal(action: () -> T): T {
        val result = CompletableFuture<T>()
        server.globalRegionScheduler.run(this) { result.complete(action()) }
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun <T> onPlayerThread(player: Player, action: () -> T): T {
        val result = CompletableFuture<T>()
        player.scheduler.run(this, { result.complete(action()) }, null)
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun onPlayer(player: Player, action: () -> Unit) {
        val done = CompletableFuture<Unit>()
        player.scheduler.run(this, {
            action()
            done.complete(Unit)
        }, null)
        done.get(10, TimeUnit.SECONDS)
    }
}
