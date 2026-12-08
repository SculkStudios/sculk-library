@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.menus

import io.papermc.paper.datacomponent.DataComponentTypes
import kotlinx.coroutines.future.asCompletableFuture
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.MerchantInventory
import org.bukkit.plugin.java.JavaPlugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuSession
import studio.sculk.inventory.Menus
import studio.sculk.inventory.menu
import studio.sculk.inventory.signPrompt
import studio.sculk.inventory.tabMenu
import studio.sculk.inventory.textPrompt
import studio.sculk.inventory.tradeMenu
import studio.sculk.item.item
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.slots
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.awaitTrue
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.Sculk
import studio.sculk.task.Answer
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/**
 * Opens a counter menu for the test client and has it click, shift-click and swap into it, page it,
 * update it from another thread and close it. Writes `results.properties` and stops the server.
 */
class MenusCheckPlugin : JavaPlugin(), Listener {
    data class Counter(val count: Int = 0, val page: Int = 1)

    private val results = Scenarios()
    private val plain = PlainTextComponentSerializer.plainText()
    private lateinit var owner: PaperRuntime
    private lateinit var menus: Menus
    private val joined = CompletableFuture<Player>()
    private val clickedOnOwnThread = CompletableFuture<Boolean>()
    private val closed = CompletableFuture<String>()
    private val clicks = LinkedBlockingQueue<String>()
    private val addRuns = AtomicInteger()
    private val nextRuns = AtomicInteger()

    private val counter = menu<Counter>(MenuLayout.chest(3)) {
        title { state -> "Page ${state.page}" }
        render { state ->
            slot(11, item(Material.LIME_DYE) { name = "Add" }) {
                addRuns.incrementAndGet()
                clickedOnOwnThread.complete(Bukkit.isOwnedByCurrentRegion(player))
                update { it.copy(count = it.count + 1) }
            }
            slot(13, item(Material.PAPER) { name = "Count ${state.count}" })
            slot(26, item(Material.ARROW) { name = "Next" }) {
                nextRuns.incrementAndGet()
                update { it.copy(page = it.page + 1) }
            }
            fill(item(Material.GRAY_STAINED_GLASS_PANE) { name = "Pane" })
        }
        onClose { state, player -> closed.complete("count ${state.count} owned ${Bukkit.isOwnedByCurrentRegion(player)}") }
    }

    private lateinit var sculk: PaperRuntime

    override fun onEnable() {
        sculk = Sculk.attach(this)
        // A runtime of its own, so the suite can close it and see every menu close.
        owner = Sculk.attach(this)
        menus = Menus(owner)
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "menus-check") { check() } }, 20)
    }

    override fun onDisable() {
        owner.close()
        sculk.close()
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        // A client that died mid-suite would close its menu and its tasks.
        event.player.isInvulnerable = true
        event.player.inventory.setItem(0, item(Material.DIAMOND) { name = "Loot" }.create())
        joined.complete(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onClick(event: InventoryClickEvent) {
        clicks.put("${event.rawSlot} ${event.click}")
    }

    private fun check() {
        try {
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val player = joined.get(30, TimeUnit.SECONDS)
                lateinit var session: MenuSession<Counter>
                results.verdict("menu-shows") {
                    session = menus.open(player, counter, Counter())
                    val window = bot.await("WINDOW")
                    val slots = bot.await("CONTENT").slots()
                    (window.fields[2] == "Page 1" && slots[11] == "Add" && slots[13] == "Count 0" && slots[0] == "Pane") to "window $window, slots $slots"
                }
                results.verdict("button-runs-on-the-players-thread") {
                    bot.click(11)
                    val owned = clickedOnOwnThread.get(15, TimeUnit.SECONDS)
                    val shown = bot.awaitSlot(13, "Count 1")
                    (owned && session.state.count == 1) to "owned $owned, state ${session.state}, shown $shown"
                }
                results.verdict("player-items-never-enter") {
                    clicks.clear()
                    bot.click(54, "SHIFT") // raw slot of the hotbar's first slot: after 27 menu and 27 storage slots
                    bot.click(4, "HOTBAR", 0)
                    // Both clicks are handled on the player's thread before the reads below can run there.
                    val seen = listOf(clicks.poll(15, TimeUnit.SECONDS), clicks.poll(15, TimeUnit.SECONDS))
                    check(seen == listOf("54 SHIFT_LEFT", "4 NUMBER_KEY")) { "the server saw clicks $seen" }
                    val menuSlot = onPlayerThread(player) { player.openInventory.topInventory.getItem(4)?.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize) }
                    val loot = onPlayerThread(player) { player.inventory.getItem(0)?.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize) }
                    (menuSlot == "Pane" && loot == "Loot") to "menu slot 4 '$menuSlot', hotbar 0 '$loot'"
                }
                results.verdict("update-from-another-thread-hops-to-the-player") {
                    session.update { it.copy(count = it.count + 10) }
                    val shown = bot.awaitSlot(13, "Count 11")
                    true to "shown $shown"
                }
                results.verdict("title-change-reopens") {
                    bot.click(26)
                    val window = bot.await("WINDOW") { it.fields[2] == "Page 2" }
                    val slots = bot.await("CONTENT").slots()
                    (slots[13] == "Count 11" && session.isOpen) to "window $window, slots $slots, open ${session.isOpen}"
                }
                results.verdict("closing-runs-on-close") {
                    bot.closeWindow()
                    val seen = closed.get(15, TimeUnit.SECONDS)
                    (seen == "count 11 owned true" && !session.isOpen && menus.open.isEmpty()) to "on close saw '$seen', open ${session.isOpen}"
                }
                results.verdict("exploit-clicks-never-take-a-menu-item") {
                    val menu = menus.open(player, counter, Counter())
                    val window = bot.await("WINDOW").fields[0].toInt()
                    bot.await("CONTENT")
                    clicks.clear()
                    bot.click(13, "DOUBLE")
                    bot.click(13, "SWAP")
                    bot.click(13, "DROPALL")
                    bot.click(13, "MIDDLE")
                    bot.click(-999)
                    bot.drag("LEFT", 0, 1, 2, 13)
                    bot.rawClick(window, 0, 13, "CLICK_ITEM", "LEFT_CLICK") // a stale state id
                    bot.rawClick(window + 7, 0, 4, "CLICK_ITEM", "LEFT_CLICK") // a window the player does not have open
                    bot.rawClick(window, 0, 13, "MOVE_TO_HOTBAR_SLOT", "SLOT_9")
                    bot.burst(20, "CLICK", "4", "SHIFT")
                    bot.await("BURST")
                    Thread.sleep(1_000) // the burst is written; give the server a moment to read and handle every click
                    val (top, held, dropped) = onPlayerThread(player) {
                        Triple(
                            player.openInventory.topInventory.contents.map { it?.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize) },
                            (player.inventory.contents.toList() + player.itemOnCursor).filterNotNull().filter { !it.isEmpty }
                                .map { it.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize) ?: it.type.name },
                            player.getNearbyEntities(8.0, 8.0, 8.0).filterIsInstance<Item>().map { "${it.itemStack.type} ${it.ticksLived} ticks old" },
                        )
                    }
                    menu.close()
                    bot.await("CLOSED")
                    val intact = top[11] == "Add" && top[13] == "Count 0" && top[26] == "Next" && top.count { it == "Pane" } == 24
                    (intact && held == listOf("Loot") && dropped.isEmpty() && menu.state.count == 0) to
                        "menu $top, the player holds $held, $dropped items dropped, state ${menu.state}, clicks seen ${clicks.size}"
                }
                results.verdict("burst-clicks-run-a-button-once-per-click") {
                    val menu = menus.open(player, counter, Counter())
                    bot.await("WINDOW")
                    bot.await("CONTENT")
                    addRuns.set(0)
                    nextRuns.set(0)
                    bot.burst(30, "CLICK", "11", "LEFT")
                    bot.burst(10, "CLICK", "26", "LEFT")
                    bot.await("BURST")
                    bot.await("BURST")
                    Thread.sleep(1_000)
                    val shown = bot.await("WINDOW") { it.fields[2] == "Page ${menu.state.page}" }
                    val state = onPlayerThread(player) { menu.state }
                    menu.close()
                    bot.await("CLOSED")
                    (state.count == addRuns.get() && state.count in 1..30 && state.page == 1 + nextRuns.get() && nextRuns.get() in 1..10) to
                        "state $state after ${addRuns.get()} add and ${nextRuns.get()} next runs, last window $shown"
                }
                results.verdict("a-purchase-is-checked-as-the-offer-actually-bought") {
                    val checked = LinkedBlockingQueue<String>()
                    onPlayerThread(player) {
                        player.inventory.clear()
                        player.inventory.setItem(0, ItemStack(Material.EMERALD, 1))
                        player.inventory.setItem(1, ItemStack(Material.DIAMOND, 1))
                    }
                    menus.trade(
                        player,
                        tradeMenu("Smith") {
                            trade(item(Material.DIRT) { name = "Dirt" }, item(Material.EMERALD)) { checked.put("dirt"); true }
                            trade(item(Material.GOLD_INGOT) { name = "Gold" }, item(Material.DIAMOND)) { checked.put("gold"); false }
                        },
                    )
                    bot.await("WINDOW") { it.fields[1] == "MERCHANT" && it.fields[2] == "Smith" }
                    bot.await("TRADES")
                    // With the first offer selected vanilla sells whichever offer the inputs pay for: select the
                    // allowed offer, then swap its emerald for the refused offer's diamond.
                    bot.selectTrade(0)
                    bot.awaitSlot(2, "Dirt")
                    bot.click(0) // the emerald onto the cursor
                    bot.click(31) // swapped for the diamond in the second hotbar slot
                    bot.click(0) // the diamond into the input
                    bot.awaitSlot(2, "Gold")
                    bot.click(2, "SHIFT")
                    val seen = checked.poll(15, TimeUnit.SECONDS)
                    bot.closeWindow()
                    awaitTrue(10.seconds, describe = { "the trade menu never closed" }) {
                        onPlayerThread(player) { player.openInventory.topInventory !is MerchantInventory }
                    }
                    val gold = onPlayerThread(player) { player.inventory.contents.filterNotNull().filter { it.type == Material.GOLD_INGOT }.sumOf { it.amount } }
                    onPlayerThread(player) {
                        player.inventory.clear()
                        player.inventory.setItem(0, item(Material.DIAMOND) { name = "Loot" }.create())
                    }
                    (seen == "gold" && gold == 0) to "the check run was '$seen', the player got $gold gold"
                }
                results.verdict("anvil-prompt-answers-checked-text") {
                    val answered = LinkedBlockingQueue<String>()
                    val prompt = textPrompt("Name your shop") {
                        initial = "Shop"
                        check { text -> if (text.length in 3..8) null else "<red>3 to 8 characters" }
                        onAnswer { who, text -> answered.put("$text owned=${Bukkit.isOwnedByCurrentRegion(who)}") }
                        onCancel { answered.put("cancelled") }
                    }
                    menus.prompt(player, prompt)
                    bot.await("WINDOW") { it.fields[1] == "ANVIL" && it.fields[2] == "Name your shop" }
                    bot.rename("No")
                    bot.awaitSlot(2, "No")
                    bot.click(2)
                    check(answered.poll(2, TimeUnit.SECONDS) == null) { "a text the check refused was answered" }
                    bot.rename("Daisy's")
                    bot.awaitSlot(2, "Daisy's")
                    bot.click(2)
                    bot.await("CLOSED")
                    val answer = answered.poll(15, TimeUnit.SECONDS)
                    menus.prompt(player, prompt)
                    bot.await("WINDOW") { it.fields[1] == "ANVIL" }
                    bot.closeWindow()
                    val cancelled = answered.poll(15, TimeUnit.SECONDS)
                    val paper = onPlayerThread(player) { player.inventory.contains(Material.PAPER) }
                    (answer == "Daisy's owned=true" && cancelled == "cancelled" && !paper) to
                        "answer '$answer', then '$cancelled', the prompt's paper given away: $paper"
                }
                results.verdict("anvil-ask-returns-the-answer-or-why-not") {
                    val prompt = textPrompt("Pick a name") { initial = "Shop" }
                    val answered = sculk.scope.async { menus.ask(player, prompt) }
                    bot.await("WINDOW") { it.fields[1] == "ANVIL" && it.fields[2] == "Pick a name" }
                    bot.rename("Daisy")
                    bot.awaitSlot(2, "Daisy")
                    bot.click(2)
                    bot.await("CLOSED")
                    val answer = answered.asCompletableFuture().get(15, TimeUnit.SECONDS)
                    val closed = sculk.scope.async { menus.ask(player, prompt) }
                    bot.await("WINDOW") { it.fields[1] == "ANVIL" }
                    bot.closeWindow()
                    val closedAnswer = closed.asCompletableFuture().get(15, TimeUnit.SECONDS)
                    val abandoned = sculk.scope.async { menus.ask(player, prompt) }
                    bot.await("WINDOW") { it.fields[1] == "ANVIL" }
                    abandoned.cancel()
                    bot.await("CLOSED")
                    (answer == Answer.Given("Daisy") && closedAnswer == Answer.Cancelled(Answer.Reason.CLOSED)) to
                        "answered $answer, then $closedAnswer, and the abandoned ask closed its anvil"
                }
                results.verdict("trade-menu-trades-and-refuses") {
                    val traded = LinkedBlockingQueue<String>()
                    onPlayerThread(player) {
                        player.inventory.clear()
                        player.inventory.addItem(ItemStack(Material.EMERALD, 1))
                    }
                    menus.trade(
                        player,
                        tradeMenu("Fisherman") {
                            trade(item(Material.COD) { name = "Fresh cod"; amount = 4 }, item(Material.EMERALD)) { traded.put("cod"); true }
                            trade(item(Material.FISHING_ROD) { name = "Rod" }, item(Material.EMERALD) { amount = 2 }) { traded.put("rod"); false }
                        },
                    )
                    bot.await("WINDOW") { it.fields[1] == "MERCHANT" && it.fields[2] == "Fisherman" }
                    val offers = bot.await("TRADES")
                    check(offers.fields[1] == "Fresh codx4|Rodx1") { "offers $offers" }
                    bot.selectTrade(0)
                    bot.awaitSlot(2, "Fresh cod")
                    bot.click(2, "SHIFT")
                    val first = traded.poll(15, TimeUnit.SECONDS)
                    onPlayerThread(player) { player.inventory.addItem(ItemStack(Material.EMERALD, 2)) }
                    bot.selectTrade(1)
                    bot.awaitSlot(2, "Rod")
                    bot.click(2, "SHIFT")
                    val second = traded.poll(15, TimeUnit.SECONDS)
                    bot.closeWindow()
                    // A close the client starts gets no reply; the server has it once the view is gone.
                    awaitTrue(10.seconds, describe = { "the trade menu never closed" }) {
                        onPlayerThread(player) { player.openInventory.topInventory !is MerchantInventory }
                    }
                    val held = onPlayerThread(player) {
                        listOf(Material.COD, Material.FISHING_ROD, Material.EMERALD).associateWith { material ->
                            player.inventory.contents.filterNotNull().filter { it.type == material }.sumOf { it.amount }
                        }
                    }
                    val ok = first == "cod" && second == "rod" &&
                        held == mapOf(Material.COD to 4, Material.FISHING_ROD to 0, Material.EMERALD to 2)
                    ok to "handlers saw '$first', '$second'; the player holds $held"
                }
                tabAndScrollChecks(player, bot)
                signChecks(player, bot)
                results.verdict("runtime-close-closes-menus") {
                    menus.open(player, counter, Counter())
                    bot.await("WINDOW")
                    owner.close()
                    bot.await("CLOSED")
                    true to "closed"
                }
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("menu-shows", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    // Tab and scroll menus with a real client: what each switch and scroll shows, a click on a list that changed
    // under the client, and floods of switches, scrolls and claims.
    private fun tabAndScrollChecks(player: Player, bot: BotDriver) {
        resetInventory(player)
        val presses = AtomicInteger()
        val switches = LinkedBlockingQueue<String>()
        val tabs = tabMenu<Int>(MenuLayout.chest(3)) {
            title("Tabs")
            buttons(listOf(0, 1))
            tab("alpha", 0) {
                icon = item(Material.WHITE_BANNER) { name = "Alpha tab" }
                selectedIcon = item(Material.LIME_BANNER) { name = "Alpha selected" }
                render {
                    slot(13, item(Material.APPLE) { name = "Alpha" }) { presses.incrementAndGet() }
                    fill(item(Material.GRAY_STAINED_GLASS_PANE) { name = "Pane" })
                }
            }
            tab("beta", 0) {
                icon = item(Material.WHITE_BANNER) { name = "Beta tab" }
                selectedIcon = item(Material.LIME_BANNER) { name = "Beta selected" }
                render {
                    slot(13, item(Material.BREAD) { name = "Beta" }) { presses.incrementAndGet() }
                    slot(15, item(Material.CAKE) { name = "Cake" })
                    fill(item(Material.GRAY_STAINED_GLASS_PANE) { name = "Pane" })
                }
            }
            onTabChange { _, from, to -> switches.put("$from>$to") }
        }
        results.verdict("tab-switch-shows-the-tabs-items") {
            clicks.clear()
            val session = menus.open(player, tabs.menu, tabs.start())
            val window = bot.await("WINDOW") { it.fields[2] == "Tabs" }.fields[0]
            shows(player, bot, window, 0 to "Alpha selected", 1 to "Beta tab", 13 to "Alpha", 15 to "Pane")
            bot.click(1)
            shows(player, bot, window, 0 to "Alpha tab", 1 to "Beta selected", 13 to "Beta", 15 to "Cake")
            val switched = switches.poll(15, TimeUnit.SECONDS)
            val reopened = bot.sees("WINDOW", 1_000)
            bot.click(0)
            shows(player, bot, window, 0 to "Alpha selected", 1 to "Beta tab", 13 to "Alpha", 15 to "Pane")
            val back = switches.poll(15, TimeUnit.SECONDS)
            val state = onPlayerThread(player) { session.state.selected }
            session.close()
            bot.await("CLOSED")
            (switched == "alpha>beta" && back == "beta>alpha" && !reopened && state == "alpha") to
                "switches '$switched', '$back', reopened $reopened, selected $state"
        }
        results.verdict("burst-tab-switches-and-clicks-never-take-an-item") {
            val session = menus.open(player, tabs.menu, tabs.start())
            val window = bot.await("WINDOW").fields[0]
            bot.await("CONTENT")
            presses.set(0)
            bot.burst(15, "CLICK", "1", "LEFT")
            bot.burst(15, "CLICK", "13", "LEFT")
            bot.burst(15, "CLICK", "0", "SHIFT")
            bot.burst(15, "CLICK", "13", "HOTBAR", "0")
            bot.burst(15, "CLICK", "15", "LEFT")
            repeat(5) { bot.await("BURST") }
            Thread.sleep(1_000)
            val (top, held, dropped) = snapshot(player)
            val selected = onPlayerThread(player) { session.state.selected }
            // The client ends up shown what the server holds: no slot is left showing an item it does not have.
            shows(player, bot, window, *top.mapIndexed { slot, name -> slot to name.orEmpty() }.toTypedArray())
            session.close()
            bot.await("CLOSED")
            val expected = if (selected == "alpha") "Alpha" else "Beta"
            val intact = top[13] == expected && top[0] in setOf("Alpha selected", "Alpha tab") && top[1] in setOf("Beta selected", "Beta tab")
            (intact && held == listOf("Loot") && dropped.isEmpty() && presses.get() <= 30) to
                "menu $top with $selected selected, the player holds $held, $dropped dropped, ${presses.get()} presses"
        }
        val entries = (0 until 40).map { "Entry $it" }
        val scrolled = menu<Int>(MenuLayout.chest(3)) {
            title("Scroll")
            render { offset ->
                val scroll = scroll(0..1, 0..8, { entries }, offset, { name -> item(Material.PAPER) { this.name = name } })
                scrollButtons(
                    scroll,
                    backSlot = 18,
                    forwardSlot = 26,
                    backIcon = item(Material.ARROW) { name = "Up" },
                    forwardIcon = item(Material.ARROW) { name = "Down" },
                ) { next -> update { next } }
            }
        }
        results.verdict("scroll-shows-the-right-rows") {
            clicks.clear()
            val session = menus.open(player, scrolled, 0)
            val window = bot.await("WINDOW") { it.fields[2] == "Scroll" }.fields[0]
            shows(player, bot, window, 0 to "Entry 0", 17 to "Entry 17", 18 to "", 26 to "Down")
            bot.click(26)
            shows(player, bot, window, 0 to "Entry 9", 17 to "Entry 26", 18 to "Up", 26 to "Down")
            bot.click(26)
            bot.click(26)
            bot.click(26)
            shows(player, bot, window, 0 to "Entry 27", 12 to "Entry 39", 13 to "", 18 to "Up", 26 to "")
            val top = onPlayerThread(player) { names(player.openInventory.topInventory.contents.toList()) }
            val offset = onPlayerThread(player) { session.state }
            session.close()
            bot.await("CLOSED")
            (offset == 3 && top[0] == "Entry 27" && top[12] == "Entry 39" && top[13] == null && top[18] == "Up" && top[26] == null) to
                "offset $offset, menu $top"
        }
        val rewards = CopyOnWriteArrayList<String>()
        val claimed = CopyOnWriteArrayList<String>()
        val claims = menu<Int>(MenuLayout.chest(3)) {
            title("Claims")
            render { offset ->
                scroll(0..1, 0..8, { rewards.toList() }, offset, { name -> item(Material.PAPER) { this.name = name } }) { reward ->
                    if (rewards.remove(reward)) {
                        claimed += reward
                        player.inventory.addItem(item(Material.PAPER) { name = reward }.create())
                    }
                    refresh()
                }
            }
        }
        results.verdict("a-click-after-the-list-changed-never-gives-a-stale-entry") {
            resetInventory(player)
            rewards.clear()
            rewards.addAll((0 until 5).map { "Reward $it" })
            claimed.clear()
            val session = menus.open(player, claims, 0)
            val window = bot.await("WINDOW") { it.fields[2] == "Claims" }.fields[0]
            shows(player, bot, window, 0 to "Reward 0", 4 to "Reward 4", 5 to "")
            // The client still shows Reward 0 in slot 0: the server's list changes without a redraw.
            onPlayerThread(player) { rewards.add(0, "Fresh") }
            bot.click(0)
            shows(player, bot, window, 0 to "Fresh", 1 to "Reward 0", 5 to "Reward 4")
            val afterStale = claimed.toList()
            Thread.sleep(500)
            bot.click(0)
            shows(player, bot, window, 0 to "Reward 0", 4 to "Reward 4", 5 to "")
            val held = onPlayerThread(player) { heldNames(player) }
            session.close()
            bot.await("CLOSED")
            (afterStale.isEmpty() && claimed == listOf("Fresh") && held.sorted() == listOf("Fresh", "Loot")) to
                "after the stale click $afterStale, then $claimed; the player holds $held"
        }
        results.verdict("burst-claims-from-a-live-list-give-each-entry-once") {
            resetInventory(player)
            rewards.clear()
            rewards.addAll((0 until 12).map { "Reward $it" })
            claimed.clear()
            val session = menus.open(player, claims, 0)
            val window = bot.await("WINDOW") { it.fields[2] == "Claims" }.fields[0]
            bot.await("CONTENT")
            bot.burst(30, "CLICK", "0", "LEFT")
            bot.burst(30, "CLICK", "1", "SHIFT")
            bot.burst(10, "CLICK", "2", "HOTBAR", "0")
            repeat(3) { bot.await("BURST") }
            Thread.sleep(1_000)
            val (top, held, dropped) = snapshot(player)
            val left = rewards.toList()
            shows(player, bot, window, *top.mapIndexed { slot, name -> slot to name.orEmpty() }.toTypedArray())
            session.close()
            bot.await("CLOSED")
            val papers = held.filter { it != "Loot" }
            val every = (claimed + left).sorted() == (0 until 12).map { "Reward $it" }.sorted()
            val shown = top.filterNotNull()
            (claimed.distinct() == claimed && papers.sorted() == claimed.sorted() && every && dropped.isEmpty() && shown == left.take(18)) to
                "claimed $claimed, left $left, the player holds $held, $dropped dropped, menu $top"
        }
    }

    // A timeout names what the server saw, as the client's log alone cannot tell a lost click from a lost update.
    private fun shows(player: Player, bot: BotDriver, window: String, vararg expected: Pair<Int, String>) {
        try {
            bot.awaitView(window, 15) { view -> expected.all { (slot, name) -> view[slot].orEmpty() == name } }
        } catch (timeout: IllegalStateException) {
            val server = onPlayerThread(player) { names(player.openInventory.topInventory.contents.toList()) }
            error("${timeout.message}; expected ${expected.toList()}, the server has $server and saw clicks ${clicks.toList()}")
        }
    }

    private fun resetInventory(player: Player) = onPlayerThread(player) {
        player.inventory.clear()
        player.setItemOnCursor(null)
        player.inventory.setItem(0, item(Material.DIAMOND) { name = "Loot" }.create())
    }

    private fun names(items: List<ItemStack?>): List<String?> = items.map { it?.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize) }

    private fun heldNames(player: Player): List<String> = (player.inventory.contents.toList() + player.itemOnCursor).filterNotNull().filter { !it.isEmpty }
        .map { it.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize) ?: it.type.name }

    /** The open menu's slots by name, what the player holds with the cursor, and items lying near them. */
    private fun snapshot(player: Player): Triple<List<String?>, List<String>, List<String>> = onPlayerThread(player) {
        Triple(
            names(player.openInventory.topInventory.contents.toList()),
            heldNames(player),
            player.getNearbyEntities(8.0, 8.0, 8.0).filterIsInstance<Item>().map { "${it.itemStack.type} ${it.ticksLived} ticks old" },
        )
    }

    // Sign prompts need Paper's client-only sign editor, which 1.21.4 lacks: there a prompt is refused.
    private fun signChecks(player: Player, bot: BotDriver) {
        val seen = LinkedBlockingQueue<String>()
        val prompt = signPrompt {
            lines = listOf("", "^^^^", "Amount")
            maxLength = 6
            onAnswer { who, lines -> seen.put("${lines.joinToString("|")} owned=${Bukkit.isOwnedByCurrentRegion(who)}") }
            onCancel { seen.put("cancelled") }
        }
        val first = menus.sign(player, prompt)
        if (first is SculkFailure.UnsupportedCapability) {
            val shown = bot.sees("SIGNEDITOR", 2000)
            results["sign-prompt-answers-plain-bounded-lines"] = if (shown) "FAIL: an editor opened" else "SKIP: ${first.message}"
            results["sign-prompt-cancels-when-the-player-leaves"] = "SKIP: ${first.message}"
            return
        }
        results.verdict("sign-prompt-answers-plain-bounded-lines") {
            // The client is sent a sign where the editor opens, then the real block back once the prompt ends.
            val placed = bot.await("BLOCK")
            val editor = bot.await("SIGNEDITOR")
            check(placed.fields.take(3) == editor.fields) { "the sign went to $placed, the editor opened at $editor" }
            bot.sign("<b>12345678", "", "Amount")
            val answer = seen.poll(15, TimeUnit.SECONDS)
            val restored = bot.await("BLOCK") { it.fields.take(3) == editor.fields }
            (answer == "<b>123||Amount| owned=true" && restored.fields[3] != placed.fields[3]) to
                "answer '$answer', the sign $placed then $restored"
        }
        results.verdict("sign-prompt-cancels-when-the-player-leaves") {
            val other = BotDriver("SculkLeaver", server.port)
            other.await("JOINED", 60)
            val leaver = checkNotNull(server.getPlayerExact("SculkLeaver")) { "SculkLeaver never joined" }
            menus.sign(leaver, prompt).getOrThrow()
            other.await("SIGNEDITOR")
            other.close()
            val ended = seen.poll(15, TimeUnit.SECONDS)
            val late = seen.poll(2, TimeUnit.SECONDS)
            (ended == "cancelled" && late == null) to "leaving gave '$ended', then '$late'"
        }
    }

    private fun <T> onPlayerThread(player: Player, read: () -> T): T {
        val result = CompletableFuture<T>()
        player.scheduler.run(this, { result.complete(read()) }, null)
        return result.get(10, TimeUnit.SECONDS)
    }
}
