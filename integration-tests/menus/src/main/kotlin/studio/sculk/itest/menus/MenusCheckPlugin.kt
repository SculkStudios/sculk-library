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
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.MerchantInventory
import org.bukkit.plugin.java.JavaPlugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuInput
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuSession
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.Menus
import studio.sculk.inventory.Workstation
import studio.sculk.inventory.confirm
import studio.sculk.inventory.pickAmount
import studio.sculk.inventory.menu
import studio.sculk.inventory.openWorkstation
import studio.sculk.inventory.signPrompt
import studio.sculk.inventory.tabMenu
import studio.sculk.inventory.textPrompt
import studio.sculk.inventory.tradeMenu
import studio.sculk.item.item
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.slots
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.awaitTrue
import studio.sculk.itest.harness.awaitValue
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.Sculk
import studio.sculk.task.Answer
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

    // Slots 11 to 13 take emeralds, 16 at most each; 15 shows the total and 26 banks what was put in.
    private lateinit var deposit: MenuInput
    private val banked = AtomicInteger()
    private val bank = menu<Int>(MenuLayout.chest(3)) {
        title("Deposit")
        deposit = input(listOf(11, 12, 13), accepts = { it.type == Material.EMERALD }, max = 16) {
            update { items(deposit).sumOf { stack -> stack.amount } }
        }
        render { total ->
            slot(15, item(Material.PAPER) { name = "Total $total" })
            slot(26, item(Material.GOLD_INGOT) { name = "Bank" }) {
                banked.addAndGet(take(deposit).sumOf { it.amount })
                update { 0 }
            }
            fill(item(Material.GRAY_STAINED_GLASS_PANE) { name = "Pane" })
        }
    }
    private val leftWith = LinkedBlockingQueue<String>()
    private val droppedBy = ConcurrentHashMap<String, Int>()
    private val droppedItems = ConcurrentHashMap.newKeySet<UUID>()

    // A deposit menu that draws every tick, counts each change and retitles on a phase another thread flips:
    // clicks race ticks, redraws and reopens of the window.
    data class Busy(val changes: Int = 0, val phase: Int = 0)

    private lateinit var busyInput: MenuInput
    private val busy = menu<Busy>(MenuLayout.chest(3)) {
        title("Busy <phase>") { mapOf("phase" to it.phase) }
        tickEvery(1)
        busyInput = input(listOf(11, 12, 13), accepts = { it.type == Material.EMERALD }, max = 16) {
            update { it.copy(changes = it.changes + 1) }
        }
        render { state ->
            animate(15, (1..4).map { frame -> item(Material.PAPER) { name = "Frame $frame" } })
            slot(16, item(Material.BOOK) { name = "Changes ${state.changes}" })
            fill(item(Material.GRAY_STAINED_GLASS_PANE) { name = "Pane" })
        }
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

    // Paper closes the view before the quit event and saves the player after it: what they hold here is kept,
    // and what the close dropped at their feet has been reported already.
    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        val name = event.player.name
        if (name in DEPOSITORS) leftWith.put("$name ${count(event.player, Material.EMERALD)} ${droppedBy.remove(name) ?: 0}")
    }

    // A view closed by the disconnect itself, not by the player's tick first, drops the cursor at the player's feet
    // (AbstractContainerMenu.removed once hasDisconnected), as Paper does for any container.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDrop(event: PlayerDropItemEvent) {
        val stack = event.itemDrop.itemStack
        if (event.player.name !in DEPOSITORS || stack.type != Material.EMERALD) return
        droppedBy.merge(event.player.name, stack.amount, Int::plus)
        droppedItems += event.itemDrop.uniqueId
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
                    session = menus.show(player, counter, Counter())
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
                results.verdict("own-values-win-over-the-menus-placeholders") {
                    val stall = menu<String>(MenuLayout.chest(1)) {
                        title("<site> of <owner>") { mapOf("site" to it) }
                        placeholders { text.placeholders(mapOf("site" to "Shared", "owner" to "Alex")) }
                        render {
                            val offer = item(Material.PAPER) {
                                name = "<site> by <owner>"
                                value("site", "Own")
                            }
                            slot(0, offer)
                        }
                    }
                    val shown = menus.show(player, stall, "Local")
                    val title = bot.await("WINDOW").fields[2]
                    val name = bot.await("CONTENT").slots()[0]
                    shown.close()
                    bot.await("CLOSED")
                    (title == "Local of Alex" && name == "Own by Alex") to "title '$title', item '$name'"
                }
                results.verdict("exploit-clicks-never-take-a-menu-item") {
                    val menu = menus.show(player, counter, Counter())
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
                    val menu = menus.show(player, counter, Counter())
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
                inputChecks(player, bot)
                navigationChecks(player, bot)
                results.verdict("runtime-close-closes-menus-and-gives-input-items-back") {
                    stockEmeralds(player)
                    val session = menus.show(player, bank, 0)
                    bot.await("WINDOW") { it.fields[2] == "Deposit" }
                    bot.await("CONTENT")
                    bot.click(54)
                    bot.click(11)
                    awaitTrue(10.seconds, describe = { "the deposit never arrived" }) { onPlayerThread(player) { session.items(deposit).isNotEmpty() } }
                    owner.close()
                    bot.await("CLOSED")
                    val held = awaitHeld(player, 60)
                    (held == 60 && dropped(player).isEmpty()) to "the player holds $held emeralds after the runtime closed"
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
            val session = menus.show(player, tabs.menu, tabs.start())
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
            val session = menus.show(player, tabs.menu, tabs.start())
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
            val session = menus.show(player, scrolled, 0)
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
            val session = menus.show(player, claims, 0)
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
            val session = menus.show(player, claims, 0)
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

    // Input slots with a real client: only accepted items go in, no click sequence makes or loses an item, and every
    // way the menu ends gives what the inputs hold back.
    private fun inputChecks(player: Player, bot: BotDriver) {
        lateinit var session: MenuSession<Int>
        var window = ""
        results.verdict("input-slot-takes-only-what-it-accepts") {
            stockEmeralds(player)
            session = menus.show(player, bank, 0)
            window = bot.await("WINDOW") { it.fields[2] == "Deposit" }.fields[0]
            bot.await("CONTENT")
            bot.click(54) // 40 emeralds from the first hotbar slot onto the cursor
            bot.click(11) // 16 go in, the cap
            bot.click(12, "RIGHT") // one more
            bot.click(54) // the other 23 back
            bot.click(55) // the dirt
            bot.click(13) // refused
            bot.click(55) // the dirt back
            awaitTrue(10.seconds, describe = { "the inputs hold ${onPlayerThread(player) { session.items(deposit) }}" }) {
                onPlayerThread(player) { session.items(deposit).map { it.amount } == listOf(16, 1) }
            }
            val shown = bot.awaitView(window, 15) { it[15] == "Total 17" }
            val dirt = onPlayerThread(player) { count(player, Material.DIRT) }
            (dirt == 10 && total(player, session) == 60) to "inputs ${onPlayerThread(player) { session.items(deposit) }}, dirt $dirt, shown $shown"
        }
        results.verdict("input-exploit-clicks-conserve-every-item") {
            clicks.clear()
            bot.burst(20, "CLICK", "56", "SHIFT") // shift-click spam from the hotbar into the inputs
            bot.burst(20, "CLICK", "11", "SHIFT") // and out again
            bot.burst(10, "CLICK", "12", "HOTBAR", "0") // number keys on an input
            bot.burst(10, "CLICK", "13", "HOTBAR", "1") // with a refused item on the key
            bot.burst(10, "CLICK", "13", "SWAP") // the offhand key
            bot.burst(10, "CLICK", "11", "DOUBLE") // double-click collect on an input
            bot.burst(10, "CLICK", "54", "DOUBLE") // and from the player's side
            bot.burst(10, "CLICK", "11", "DROPALL")
            bot.burst(10, "CLICK", "12", "MIDDLE")
            repeat(9) { bot.await("BURST") }
            bot.click(54)
            bot.drag("LEFT", 11, 12, 13) // a drag over the inputs
            bot.drag("RIGHT", 12, 15, 26) // and one reaching the buttons
            bot.drag("LEFT", 13, 30, 31) // and one into the player's own inventory
            bot.click(54)
            Thread.sleep(1_000)
            val (top, _, items) = snapshot(player)
            val inputs = onPlayerThread(player) { session.items(deposit) }
            val all = total(player, session)
            val intact = top[15]?.startsWith("Total") == true && top[26] == "Bank" && top.count { it == "Pane" } == 22
            val clean = inputs.all { it.type == Material.EMERALD && it.amount in 1..16 }
            (all == 60 && intact && clean && items.isEmpty() && onPlayerThread(player) { count(player, Material.DIRT) } == 10) to
                "emeralds $all, inputs $inputs, menu $top, dropped $items, ${clicks.size} clicks seen in window $window"
        }
        results.verdict("closing-during-clicks-gives-every-input-item-back") {
            bot.burst(15, "CLICK", "56", "SHIFT")
            bot.burst(15, "CLICK", "12", "LEFT")
            bot.closeWindow()
            repeat(2) { bot.await("BURST") }
            awaitTrue(10.seconds, describe = { "the deposit menu never closed" }) { onPlayerThread(player) { !session.isOpen } }
            Thread.sleep(500)
            val held = awaitHeld(player, 60)
            (held == 60 && onPlayerThread(player) { session.items(deposit) }.isEmpty() && dropped(player).isEmpty()) to
                "the player holds $held emeralds, the inputs ${onPlayerThread(player) { session.items(deposit) }}"
        }
        results.verdict("a-bank-button-takes-the-input-items-once") {
            stockEmeralds(player)
            banked.set(0)
            val banking = menus.show(player, bank, 0)
            bot.await("WINDOW") { it.fields[2] == "Deposit" }
            bot.await("CONTENT")
            bot.click(54)
            bot.click(11)
            bot.click(12)
            bot.click(54)
            bot.burst(10, "CLICK", "26", "LEFT")
            bot.await("BURST")
            Thread.sleep(1_000)
            val held = onPlayerThread(player) { count(player, Material.EMERALD) }
            banking.close()
            bot.await("CLOSED")
            val after = awaitHeld(player, held)
            (banked.get() == 32 && held == 28 && after == 28) to "banked ${banked.get()}, the player held $held then $after"
        }
        results.verdict("leaving-gives-input-items-back") {
            val other = BotDriver("SculkDepositor", server.port)
            other.await("JOINED", 60)
            val depositor = joined("SculkDepositor")
            onPlayerThread(depositor) {
                depositor.inventory.clear()
                depositor.inventory.setItem(0, ItemStack(Material.EMERALD, 30))
            }
            val theirs = menus.show(depositor, bank, 0)
            other.await("WINDOW") { it.fields[2] == "Deposit" }
            other.await("CONTENT")
            other.click(54)
            other.click(11)
            other.click(12)
            awaitTrue(10.seconds, describe = { "the depositor's items never went in" }) {
                onPlayerThread(depositor) { theirs.items(deposit).sumOf { it.amount } == 30 }
            }
            other.close()
            val left = leftWith.poll(15, TimeUnit.SECONDS)
            (left == "SculkDepositor 30 0") to "the depositor left holding and dropping $left emeralds"
        }
        results.verdict("input-clicks-racing-ticks-redraws-and-reopens-conserve-every-item") {
            stockEmeralds(player)
            val racing = menus.show(player, busy, Busy())
            bot.await("WINDOW") { it.fields[2].startsWith("Busy") }
            bot.await("CONTENT")
            val flipping = AtomicBoolean(true)
            val flipper = thread(name = "menus-flipper") {
                while (flipping.get()) {
                    racing.update { it.copy(phase = 1 - it.phase) }
                    Thread.sleep(40)
                }
            }
            bot.burst(30, "CLICK", "54", "LEFT") // the cursor picks up and puts down the hotbar's emeralds
            bot.burst(30, "CLICK", "11", "LEFT") // and puts them in and takes them out
            bot.burst(30, "CLICK", "56", "SHIFT")
            bot.burst(30, "CLICK", "12", "SHIFT")
            bot.burst(15, "CLICK", "13", "HOTBAR", "0")
            bot.burst(15, "CLICK", "12", "SWAP")
            bot.burst(15, "CLICK", "11", "DOUBLE")
            bot.burst(15, "CLICK", "15", "LEFT") // the animated slot
            repeat(8) { bot.await("BURST") }
            bot.click(54)
            bot.drag("LEFT", 11, 12, 13)
            bot.drag("RIGHT", 13, 15, 16)
            flipping.set(false)
            flipper.join(5_000)
            Thread.sleep(1_000)
            val during = total(player, racing, busyInput)
            racing.close()
            awaitTrue(10.seconds, describe = { "the busy menu never closed" }) { onPlayerThread(player) { !racing.isOpen } }
            val after = awaitHeld(player, 60)
            val icons = onPlayerThread(player) { heldNames(player).filter { it.startsWith("Frame") || it.startsWith("Changes") || it == "Pane" } }
            (during == 60 && after == 60 && icons.isEmpty() && dropped(player).isEmpty()) to
                "emeralds $during while open, $after after closing, icons held $icons, dropped ${dropped(player)}"
        }
        results.verdict("disconnecting-mid-clicks-gives-every-input-item-back") {
            val other = BotDriver("SculkRusher", server.port)
            other.await("JOINED", 60)
            val rusher = joined("SculkRusher")
            onPlayerThread(rusher) {
                rusher.inventory.clear()
                rusher.inventory.setItem(0, ItemStack(Material.EMERALD, 30))
            }
            val theirs = menus.show(rusher, bank, 0)
            other.await("WINDOW") { it.fields[2] == "Deposit" }
            other.await("CONTENT")
            other.click(54)
            other.click(11)
            awaitTrue(10.seconds, describe = { "the rusher's items never went in" }) {
                onPlayerThread(rusher) { theirs.items(deposit).isNotEmpty() }
            }
            // The connection drops while these are still arriving, with items on the cursor and in the inputs.
            other.burst(40, "CLICK", "12", "RIGHT")
            other.burst(40, "CLICK", "54", "LEFT")
            other.close()
            // Whether the player's tick or the disconnect closes the view first is a race: the first puts the cursor
            // back in the inventory, the second drops it at the rusher's feet. Either way all 30 are accounted for.
            val left = leftWith.poll(15, TimeUnit.SECONDS)?.split(' ')
            val held = left?.getOrNull(1)?.toIntOrNull()
            val atFeet = left?.getOrNull(2)?.toIntOrNull()
            val near = dropped(player, except = droppedItems)
            (held != null && atFeet != null && held + atFeet == 30 && near.isEmpty()) to
                "the rusher left holding $held and dropped $atFeet at their feet, dropped near the test player $near"
        }
    }

    // Pushed menus and the asking presets with a real client: back and forward reopen the right state, and a
    // preset answers once however fast the client clicks.
    private fun navigationChecks(player: Player, bot: BotDriver) {
        resetInventory(player)
        results.verdict("back-and-forward-reopen-the-pushed-menus") {
            menus.show(player, levels, 1)
            bot.await("WINDOW") { it.fields[2] == "Level 1" }
            bot.click(0)
            bot.await("WINDOW") { it.fields[2] == "Level 2" }
            bot.click(0)
            bot.await("WINDOW") { it.fields[2] == "Level 3" }
            bot.click(8)
            bot.await("WINDOW") { it.fields[2] == "Level 2" }
            bot.click(8)
            bot.await("WINDOW") { it.fields[2] == "Level 1" }
            bot.click(7)
            val forward = bot.await("WINDOW") { it.fields[2] == "Level 2" }
            val state = onPlayerThread(player) { menus.open.singleOrNull()?.state }
            menus.open.forEach { it.close() }
            bot.await("CLOSED")
            (state == 2) to "forward reached $forward with state $state"
        }
        results.verdict("a-confirm-preset-answers-once") {
            val answer = sculk.scope.async { menus.confirm(player, "Sure?") }
            bot.await("WINDOW") { it.fields[2] == "Sure?" }
            bot.await("CONTENT")
            bot.burst(10, "CLICK", "11", "LEFT")
            bot.burst(10, "CLICK", "15", "LEFT")
            repeat(2) { bot.await("BURST") }
            val given = answer.asCompletableFuture().get(15, TimeUnit.SECONDS)
            bot.await("CLOSED")
            val (_, held, dropped) = snapshot(player)
            (given == Answer.Given(true) && held == listOf("Loot") && dropped.isEmpty()) to "answered $given, the player holds $held"
        }
        results.verdict("a-ticking-menu-animates-its-frames") {
            menus.show(player, spinner, 0)
            bot.await("WINDOW") { it.fields[2] == "Spinner" }
            bot.awaitSlot(0, "Frame 2")
            bot.awaitSlot(0, "Frame 3")
            bot.awaitSlot(0, "Frame 1")
            menus.open.forEach { it.close() }
            bot.await("CLOSED")
            val stopped = !bot.sees("SLOT", 1_000)
            stopped to "slots kept changing after the menu closed: ${!stopped}"
        }
        results.verdict("a-workstation-opens-without-its-block-and-hands-back-what-it-held") {
            onPlayerThread(player) { player.inventory.clear() }
            menus.openWorkstation(player, Workstation.CRAFTING, "<primary>Workbench for <name>", mapOf("name" to "<red>SculkBot"))
            val window = bot.await("WINDOW") { it.fields[1] == "CRAFTING" }
            onPlayerThread(player) { player.openInventory.topInventory.setItem(1, ItemStack(Material.DIAMOND, 2)) }
            bot.closeWindow()
            // A close the client sends is not echoed back, so the server's side is read until the grid is emptied.
            var diamonds = 0
            repeat(50) {
                if (diamonds != 2) {
                    Thread.sleep(100)
                    diamonds = onPlayerThread(player) { player.inventory.all(Material.DIAMOND).values.sumOf { it.amount } }
                }
            }
            (window.fields[2] == "Workbench for <red>SculkBot" && diamonds == 2) to "window $window, diamonds back $diamonds"
        }
        results.verdict("a-pick-amount-preset-answers-the-amount-shown") {
            val answer = sculk.scope.async { menus.pickAmount(player, "Amount", 1..20, initial = 5) }
            val window = bot.await("WINDOW") { it.fields[2] == "Amount" }.fields[0]
            bot.await("CONTENT")
            bot.click(16)
            shows(player, bot, window, 13 to "15")
            bot.click(11)
            shows(player, bot, window, 13 to "14")
            bot.click(22)
            val given = answer.asCompletableFuture().get(15, TimeUnit.SECONDS)
            bot.await("CLOSED")
            (given == Answer.Given(14)) to "answered $given"
        }
    }

    private val spinner = menu<Int>(MenuLayout.chest(1)) {
        title("Spinner")
        tickEvery(2)
        render {
            animate(0, (1..3).map { frame -> item(Material.PAPER) { name = "Frame $frame" } }, everyTicks = 4)
        }
    }

    private val levels: MenuSpec<Int> = menu<Int>(MenuLayout.chest(1)) {
        title("Level <level>") { mapOf("level" to it) }
        render { level ->
            slot(0, item(Material.BOOK) { name = "Deeper" }) { push(levels, level + 1) }
            backButton(8, item(Material.ARROW) { name = "Back" })
            forwardButton(7, item(Material.ARROW) { name = "Forward" })
        }
    }

    private fun stockEmeralds(player: Player) = onPlayerThread(player) {
        player.inventory.clear()
        player.setItemOnCursor(null)
        player.inventory.setItem(0, ItemStack(Material.EMERALD, 40))
        player.inventory.setItem(1, ItemStack(Material.DIRT, 10))
        player.inventory.setItem(2, ItemStack(Material.EMERALD, 20))
    }

    private fun count(player: Player, material: Material): Int =
        (player.inventory.contents.toList() + player.itemOnCursor).filterNotNull().filter { it.type == material }.sumOf { it.amount }

    // Every emerald the player owns: their inventory, their cursor and what the inputs hold for them.
    private fun total(player: Player, session: MenuSession<*>, input: MenuInput = deposit): Int =
        onPlayerThread(player) { count(player, Material.EMERALD) + session.items(input).sumOf { it.amount } }

    private fun dropped(player: Player, except: Set<UUID> = emptySet()): List<String> = onPlayerThread(player) {
        player.getNearbyEntities(8.0, 8.0, 8.0).filterIsInstance<Item>().filter { it.uniqueId !in except }
            .map { "${it.itemStack.type} x${it.itemStack.amount}" }
    }

    // The client's cursor goes back to its inventory when a window closes, which the server may see a moment later.
    private fun awaitHeld(player: Player, expected: Int): Int {
        runCatching { awaitTrue(5.seconds, describe = { "" }) { onPlayerThread(player) { count(player, Material.EMERALD) } == expected } }
        return onPlayerThread(player) { count(player, Material.EMERALD) }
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
            val leaver = joined("SculkLeaver")
            menus.sign(leaver, prompt).getOrThrow()
            other.await("SIGNEDITOR")
            other.close()
            val ended = seen.poll(15, TimeUnit.SECONDS)
            val late = seen.poll(2, TimeUnit.SECONDS)
            (ended == "cancelled" && late == null) to "leaving gave '$ended', then '$late'"
        }
    }

    private companion object {
        val DEPOSITORS = setOf("SculkDepositor", "SculkRusher")
    }

    // The bot reports its join before the server lists the player, so wait for the server too.
    private fun joined(name: String): Player = checkNotNull(awaitValue(20.seconds) { server.getPlayerExact(name) }) { "$name never joined" }

    private fun <T> onPlayerThread(player: Player, read: () -> T): T {
        val result = CompletableFuture<T>()
        player.scheduler.run(this, { result.complete(read()) }, null)
        return result.get(10, TimeUnit.SECONDS)
    }
}
