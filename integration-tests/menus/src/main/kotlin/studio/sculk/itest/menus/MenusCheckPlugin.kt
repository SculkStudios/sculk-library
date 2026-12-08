@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.menus

import io.papermc.paper.datacomponent.DataComponentTypes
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
import studio.sculk.inventory.textPrompt
import studio.sculk.inventory.tradeMenu
import studio.sculk.item.item
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.slots
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Opens a counter menu for the test client and has it click, shift-click and swap into it, page it,
 * update it from another thread and close it. Writes `results.properties` and stops the server.
 */
class MenusCheckPlugin : JavaPlugin(), Listener {
    data class Counter(val count: Int = 0, val page: Int = 1)

    private val results = sortedMapOf<String, String>()
    private val plain = PlainTextComponentSerializer.plainText()
    private val scope = ResourceScope.root("menus-check")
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

    override fun onEnable() {
        menus = Menus(this, scope)
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "menus-check") { check() } }, 20)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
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
                verdict("menu-shows") {
                    session = menus.open(player, counter, Counter())
                    val window = bot.await("WINDOW")
                    val slots = bot.await("CONTENT").slots()
                    (window.fields[2] == "Page 1" && slots[11] == "Add" && slots[13] == "Count 0" && slots[0] == "Pane") to "window $window, slots $slots"
                }
                verdict("button-runs-on-the-players-thread") {
                    bot.click(11)
                    val owned = clickedOnOwnThread.get(15, TimeUnit.SECONDS)
                    val shown = bot.awaitSlot(13, "Count 1")
                    (owned && session.state.count == 1) to "owned $owned, state ${session.state}, shown $shown"
                }
                verdict("player-items-never-enter") {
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
                verdict("update-from-another-thread-hops-to-the-player") {
                    session.update { it.copy(count = it.count + 10) }
                    val shown = bot.awaitSlot(13, "Count 11")
                    true to "shown $shown"
                }
                verdict("title-change-reopens") {
                    bot.click(26)
                    val window = bot.await("WINDOW") { it.fields[2] == "Page 2" }
                    val slots = bot.await("CONTENT").slots()
                    (slots[13] == "Count 11" && session.isOpen) to "window $window, slots $slots, open ${session.isOpen}"
                }
                verdict("closing-runs-on-close") {
                    bot.closeWindow()
                    val seen = closed.get(15, TimeUnit.SECONDS)
                    (seen == "count 11 owned true" && !session.isOpen && menus.open.isEmpty()) to "on close saw '$seen', open ${session.isOpen}"
                }
                verdict("exploit-clicks-never-take-a-menu-item") {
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
                            player.getNearbyEntities(8.0, 8.0, 8.0).count { it is Item },
                        )
                    }
                    menu.close()
                    bot.await("CLOSED")
                    val intact = top[11] == "Add" && top[13] == "Count 0" && top[26] == "Next" && top.count { it == "Pane" } == 24
                    (intact && held == listOf("Loot") && dropped == 0 && menu.state.count == 0) to
                        "menu $top, the player holds $held, $dropped items dropped, state ${menu.state}, clicks seen ${clicks.size}"
                }
                verdict("burst-clicks-run-a-button-once-per-click") {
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
                verdict("a-purchase-is-checked-as-the-offer-actually-bought") {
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
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                    while (onPlayerThread(player) { player.openInventory.topInventory is MerchantInventory }) {
                        check(System.nanoTime() < deadline) { "the trade menu never closed" }
                        Thread.sleep(50)
                    }
                    val gold = onPlayerThread(player) { player.inventory.contents.filterNotNull().filter { it.type == Material.GOLD_INGOT }.sumOf { it.amount } }
                    onPlayerThread(player) {
                        player.inventory.clear()
                        player.inventory.setItem(0, item(Material.DIAMOND) { name = "Loot" }.create())
                    }
                    (seen == "gold" && gold == 0) to "the check run was '$seen', the player got $gold gold"
                }
                verdict("anvil-prompt-answers-checked-text") {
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
                verdict("trade-menu-trades-and-refuses") {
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
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                    while (onPlayerThread(player) { player.openInventory.topInventory is MerchantInventory }) {
                        check(System.nanoTime() < deadline) { "the trade menu never closed" }
                        Thread.sleep(50)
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
                signChecks(player, bot)
                verdict("scope-close-closes-menus") {
                    menus.open(player, counter, Counter())
                    bot.await("WINDOW")
                    scope.close()
                    bot.await("CLOSED")
                    true to "closed"
                }
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("menu-shows", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        File(dataFolder, "results.properties").writeText(results.entries.joinToString("\n", postfix = "\n") { (key, value) -> "$key=$value" })
        server.globalRegionScheduler.run(this) { server.shutdown() }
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
        verdict("sign-prompt-answers-plain-bounded-lines") {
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
        verdict("sign-prompt-cancels-when-the-player-leaves") {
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

    private fun verdict(name: String, block: () -> Pair<Boolean, String>) {
        results[name] = try {
            val (ok, detail) = block()
            if (ok) "PASS" else "FAIL: $detail"
        } catch (failure: Throwable) {
            "FAIL: ${failure::class.simpleName}: ${failure.message}"
        }
    }
}
