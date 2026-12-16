package studio.sculk.itest.examples

import com.example.shop.DiamondShop
import com.example.shop.PointsTable
import com.example.shop.SwordShop
import com.example.shop.VotePoints
import com.example.shop.rewardVoters
import kotlinx.coroutines.launch
import org.bukkit.Material
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import studio.sculk.SculkFailure
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.harness.Scenarios
import studio.sculk.paper.PaperRuntime
import studio.sculk.vault.testing.FakeEconomy
import studio.sculk.votifier.testing.FakeVotes
import java.io.File
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The code the docs show, run as a reader runs it: the finished plugin of "Your first plugin", and the sales and vote
 * reward of the integration guides. Every class under `com.example` is compiled from the pages' own code blocks.
 */
internal class GuideChecks(
    private val results: Scenarios,
    private val runtime: PaperRuntime,
    private val bot: BotDriver,
    private val player: Player,
    private val onPlayer: (() -> Any?) -> Any?,
) {
    /** The tutorial's plugin; [scoreboards] says whether this server can show its sidebar. */
    fun tutorial(warps: Plugin?, scoreboards: Boolean) {
        results.verdict("tutorial-saves-a-warp") {
            checkNotNull(warps) { "the server did not load Warps" }
            check(warps.isEnabled) { "Warps is disabled: its start() failed" }
            awaitAnswer("/setwarp spawn", "Saved warp spawn.")
            File(warps.dataFolder, "warps.db").isFile to "warps.db was not written"
        }
        results.verdict("tutorial-lists-warps-in-a-menu") {
            bot.command("/warps")
            bot.await("WINDOW") { it.fields[2] == "Warps" }
            bot.awaitSlot(0, "spawn")
            bot.closeWindow()
            true to ""
        }
        results.verdict("tutorial-reloads-its-config") {
            awaitAnswer("/warps reload", "Reloaded config.yml.")
            true to ""
        }
        results.verdict("tutorial-sidebar-counts-warps") {
            if (scoreboards) {
                // Two plugins cannot show one player a sidebar, so the HUD example gives its own up first.
                bot.command("/hud")
                bot.awaitState("SIDEBAR", "Warps") { "Saved: 1" in it.fields[1].split('|') }
            }
            true to ""
        }
    }

    fun lobby() {
        results.verdict("lobby-answers-a-player") {
            awaitAnswer("/coins", "You have 0 coins.")
            true to ""
        }
    }

    fun shops() {
        val economy = FakeEconomy().apply { open(player.uniqueId, balances = mapOf("coins" to BigDecimal(100))) }
        val swords = SwordShop(runtime, economy)
        results.verdict("guide-sale-with-a-full-inventory-drops-the-item") {
            sold(Material.DIAMOND_SWORD) { swords.sell(player, BigDecimal(60)) }
        }
        results.verdict("guide-sale-tells-a-player-who-cannot-pay") {
            finish { swords.sell(player, BigDecimal(60)) }
            val said = bot.await("CHAT") { it.fields[0].startsWith("You cannot pay") }.fields[0]
            (said == "You cannot pay 60: insufficient funds") to "said '$said'"
        }

        val table = MemoryTable().apply { rows[player.uniqueId] = 40 }
        val points = VotePoints(table)
        val diamonds = DiamondShop(runtime, points)
        results.verdict("guide-points-sale-with-a-full-inventory-drops-the-item") {
            sold(Material.DIAMOND) { diamonds.sell(player) }
        }
        results.verdict("guide-points-sale-tells-a-player-who-cannot-pay") {
            finish { diamonds.sell(player) }
            val said = bot.await("CHAT") { it.fields[0].startsWith("A diamond costs") }.fields[0]
            (said == "A diamond costs 30 points; you have 10.") to "said '$said'"
        }
        results.verdict("guide-points-refuse-zero-and-less") {
            var refused = 0
            finish {
                listOf(0L, -30L).forEach { amount ->
                    if (points.withdraw(player.uniqueId, amount) is SculkFailure.InvalidInput) refused++
                    if (points.deposit(player.uniqueId, amount) is SculkFailure.InvalidInput) refused++
                }
            }
            (refused == 4 && table.rows[player.uniqueId] == 10L) to "$refused of 4 calls refused, ${table.rows[player.uniqueId]} points left"
        }

        val votes = FakeVotes(runtime.scope)
        rewardVoters(votes)
        results.verdict("guide-vote-reward-with-a-full-inventory-drops-the-item") {
            // The reward is given after the vote is delivered; its thanks says when, and only arrives if no server thread waits.
            sold(Material.DIAMOND, handedOver = { bot.await("CHAT") { it.fields[0] == "Thanks for voting on a list!" } }) {
                votes.fire(player.name, "a list", player.uniqueId)
            }
        }
    }

    /** Runs [command] until it answers [expected]; while its plugin is still starting, its gate answers instead. */
    private fun awaitAnswer(command: String, expected: String) {
        repeat(STARTING_TRIES) {
            bot.command(command)
            if (bot.await("CHAT") { it.fields[0] == expected || it.fields[0] == STARTING }.fields[0] == expected) return
            Thread.sleep(STARTING_WAIT_MILLIS)
        }
        error("the plugin never finished starting")
    }

    /** Runs [sale] for a player with no free slot and no stack of [bought], waits for [handedOver], and looks for it at their feet. */
    private fun sold(bought: Material, handedOver: () -> Unit = {}, sale: suspend () -> Unit): Pair<Boolean, String> {
        onPlayer {
            player.inventory.storageContents = Array(player.inventory.storageContents.size) { ItemStack(Material.COBBLESTONE, 64) }
            dropped(bought).forEach(Item::remove)
        }
        finish(sale)
        handedOver()
        val (held, lying) = onPlayer {
            val held = player.inventory.contents.filterNotNull().filter { it.type == bought }.sumOf { it.amount }
            held to dropped(bought).sumOf { it.itemStack.amount }
        } as Pair<*, *>
        onPlayer { dropped(bought).forEach(Item::remove) }
        return (held == 0 && lying == 1) to "$held $bought held and $lying on the ground after a sale to a full inventory"
    }

    private fun dropped(type: Material): List<Item> =
        player.getNearbyEntities(REACH, REACH, REACH).filterIsInstance<Item>().filter { it.itemStack.type == type }

    private fun finish(action: suspend () -> Unit) {
        val done = CompletableFuture<Unit>()
        runtime.scope.launch {
            try {
                action()
                done.complete(Unit)
            } catch (failure: Throwable) {
                done.completeExceptionally(failure)
            }
        }
        done.get(WAIT_SECONDS, TimeUnit.SECONDS)
    }

    private class MemoryTable : PointsTable {
        val rows = ConcurrentHashMap<UUID, Long>()

        override suspend fun spend(player: UUID, amount: Long): Boolean {
            var spent = false
            rows.computeIfPresent(player) { _, held -> if (held < amount) held else (held - amount).also { spent = true } }
            return spent
        }

        override suspend fun add(player: UUID, amount: Long) {
            rows.merge(player, amount, Long::plus)
        }

        override suspend fun points(player: UUID): Long = rows[player] ?: 0
    }

    private companion object {
        const val REACH = 8.0
        const val WAIT_SECONDS = 30L
        const val STARTING = "The plugin is still starting. Try again in a moment."
        const val STARTING_TRIES = 120
        const val STARTING_WAIT_MILLIS = 250L
    }
}
