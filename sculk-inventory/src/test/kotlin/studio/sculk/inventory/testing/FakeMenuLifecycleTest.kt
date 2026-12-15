@file:OptIn(SculkExperimental::class, ExperimentalCoroutinesApi::class)

package studio.sculk.inventory.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuLeaveReason
import studio.sculk.inventory.menu
import studio.sculk.item.item
import studio.sculk.testkit.paper.FakePlayer

/** What a menu does over its life, driven through [FakeMenu] with a [FakePlayer] and a test's own scope. */
class FakeMenuLifecycleTest {
    private val steve = FakePlayer("Steve")
    private val gem = item(Material.EMERALD)
    private val pane = item(Material.GRAY_STAINED_GLASS_PANE)

    @Test
    fun `work a click launches runs on the scope the test gives and reaches the menu when it resumes`() = runTest {
        val loaded = CompletableDeferred<Int>()
        val wallet = menu<Int>(MenuLayout.chest(1)) {
            render {
                slot(0, gem) {
                    launch {
                        val gold = loaded.await()
                        update { gold }
                    }
                }
            }
        }
        val fake = FakeMenu(wallet, 0, steve.player, scope = this)
        fake.click(0)
        runCurrent()
        assertEquals(0, fake.state)
        loaded.complete(42)
        advanceUntilIdle()
        assertEquals(42, fake.state)
    }

    @Test
    fun `two rapid clicks on an exclusive purchase never both run it`() = runTest {
        var bought = 0
        val paid = CompletableDeferred<Unit>()
        val shop = menu<Int>(MenuLayout.chest(1)) {
            render {
                slot(0, gem) {
                    launchExclusive {
                        paid.await()
                        bought++
                        update { it + 1 }
                    }
                }
            }
        }
        val fake = FakeMenu(shop, 0, steve.player, scope = this)
        val first = fake.click(0)
        val second = fake.click(0)
        assertTrue(first && second, "both clicks reached the button")
        paid.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, bought, "the second click found the purchase still running and started nothing")
        fake.click(0)
        advanceUntilIdle()
        assertEquals(2, bought, "once the purchase finished, the next click buys again")
    }

    @Test
    fun `a purchase still running holds back clicks in the menu it opened`() = runTest {
        var bought = 0
        val paid = CompletableDeferred<Unit>()
        val receipt = menu<Int>(MenuLayout.chest(1)) {
            render { slot(0, gem) { launchExclusive { bought++ } } }
        }
        val shop = menu<Int>(MenuLayout.chest(1)) {
            render {
                slot(0, gem) {
                    launchExclusive {
                        paid.await()
                        bought++
                    }
                    show(receipt, 0)
                }
            }
        }
        val fake = FakeMenu(shop, 0, steve.player, scope = this)
        fake.click(0)
        runCurrent()
        val next = fake.next(receipt)
        next.click(0)
        runCurrent()
        assertEquals(0, bought, "the guard belongs to the player, not to one menu")
        paid.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, bought)
    }

    @Test
    fun `a player who leaves, or a runtime that closes, ends the work a click launched as a server does`() = runTest {
        for (reason in listOf(MenuLeaveReason.LEFT, MenuLeaveReason.SHUT_DOWN)) {
            val events = mutableListOf<String>()
            val paid = CompletableDeferred<Unit>()
            val receipt = menu<Int>(MenuLayout.chest(1)) {
                onLeave { _, _, _ ->
                    runCurrent()
                    events += "left"
                }
            }
            val shop = menu<Int>(MenuLayout.chest(1)) {
                render {
                    slot(0, gem) {
                        launchExclusive {
                            try {
                                paid.await()
                                events += "delivered"
                            } finally {
                                events += "cancelled"
                            }
                        }
                        show(receipt, 0)
                    }
                }
            }
            val fake = FakeMenu(shop, 0, steve.player, scope = this)
            fake.click(0)
            runCurrent()
            fake.next(receipt).leave(reason)
            paid.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("left", "cancelled"), events, "$reason")
        }
    }

    @Test
    fun `work a click launched goes on when its menu closes or another takes its place`() = runTest {
        for (reason in listOf(MenuLeaveReason.CLOSED, MenuLeaveReason.REPLACED)) {
            var delivered = false
            val paid = CompletableDeferred<Unit>()
            val shop = menu<Int>(MenuLayout.chest(1)) {
                render {
                    slot(0, gem) {
                        launch {
                            paid.await()
                            delivered = true
                        }
                    }
                }
            }
            val fake = FakeMenu(shop, 0, steve.player, scope = this)
            fake.click(0)
            runCurrent()
            fake.leave(reason)
            paid.complete(Unit)
            advanceUntilIdle()
            assertTrue(delivered, "$reason")
        }
    }

    @Test
    fun `exclusive work under different keys runs side by side`() = runTest {
        val started = mutableListOf<String>()
        val never = CompletableDeferred<Unit>()
        val board = menu<Int>(MenuLayout.chest(1)) {
            render {
                listOf("claim", "spin").forEachIndexed { index, key ->
                    slot(index, gem) {
                        launchExclusive(key) {
                            started += key
                            never.await()
                        }
                    }
                }
            }
        }
        val fake = FakeMenu(board, 0, steve.player, scope = this)
        fake.click(0)
        fake.click(1)
        fake.click(0)
        runCurrent()
        assertEquals(listOf("claim", "spin"), started)
        never.complete(Unit)
    }

    @Test
    fun `launching without a scope is refused, as the fake would have nowhere to run it`() {
        val launching = menu(MenuLayout.HOPPER) { render { slot(0, gem) { launchExclusive { } } } }
        assertThrows<UnsupportedOperationException> { FakeMenu(launching, Unit, steve.player).click(0) }
    }

    @Test
    fun `leave runs once with the reason the view ended for`() {
        val reasons = mutableListOf<MenuLeaveReason>()
        val next = menu(MenuLayout.HOPPER) { render { } }
        val menu = menu<Int>(MenuLayout.chest(1)) {
            render { slot(0, gem) { show(next) } }
            onLeave { _, _, reason -> reasons += reason }
        }
        FakeMenu(menu, 0, steve.player).apply { click(0) }
        FakeMenu(menu, 0, steve.player).apply {
            close()
            close()
        }
        FakeMenu(menu, 0, steve.player).apply {
            leave(MenuLeaveReason.LEFT)
            leave(MenuLeaveReason.SHUT_DOWN)
        }
        assertEquals(listOf(MenuLeaveReason.REPLACED, MenuLeaveReason.CLOSED, MenuLeaveReason.LEFT), reasons)
    }

    @Test
    fun `a menu ended without its close handler still runs its leave handler`() {
        val heard = mutableListOf<String>()
        val menu = menu<Int>(MenuLayout.chest(1)) {
            render { }
            onClose { _, _ -> heard += "close" }
            onLeave { _, _, reason -> heard += "leave $reason" }
        }
        FakeMenu(menu, 0, steve.player).apply {
            leaveWithoutClose()
            close()
        }
        assertEquals(listOf("leave SHUT_DOWN"), heard)
    }

    @Test
    fun `an interval drawn from the state ticks quickly while it spins and stops when it settles`() {
        data class Reel(val spinning: Boolean, val frame: Int = 0)
        val sounds = mutableListOf<Long>()
        val wheel = menu<Reel>(MenuLayout.chest(1)) {
            tickEvery { if (it.spinning) 1 else 0 }
            onTick {
                sounds += ticks
                if (ticks >= 3) update { it.copy(spinning = false) } else update { it.copy(frame = it.frame + 1) }
            }
            render { reel -> slot(0, if (reel.spinning) gem else pane) { update { it.copy(spinning = true) } } }
        }
        val fake = FakeMenu(wheel, Reel(spinning = false), steve.player)
        fake.tick(10)
        assertEquals(emptyList<Long>(), sounds, "a settled reel does not tick")
        fake.click(0)
        fake.tick(10)
        assertEquals(listOf(1L, 2L, 3L), sounds, "the hook ran once per tick, never from a render")
        assertEquals(Reel(spinning = false, frame = 2), fake.state)
    }

    @Test
    fun `a title and layout drawn from the state follow it`() {
        data class Roster(val names: List<String>, val header: String)
        val roster = menu<Roster>(MenuLayout.chest(1)) {
            title({ it.header }) { mapOf("count" to it.names.size) }
            layout { MenuLayout.chest((it.names.size + 8) / 9 + 1) }
            render { state -> state.names.forEachIndexed { index, _ -> slot(index, gem) } }
        }
        val fake = FakeMenu(roster, Roster(listOf("a"), "<primary>Team <count>"), steve.player)
        assertEquals(MenuLayout.chest(2), fake.layout)
        assertEquals("<primary>Team <count>", fake.title)
        assertEquals(mapOf("count" to 1), fake.titleValues)
        val bigger = FakeMenu(roster, Roster((1..12).map { "$it" }, "Big"), steve.player)
        assertEquals(MenuLayout.chest(3), bigger.layout)
        assertEquals(12, bigger.items.size)
    }

    @Test
    fun `a layout that follows the state refuses a pattern, whose slots belong to one layout`() {
        assertThrows<IllegalArgumentException> {
            menu<Int>(MenuLayout.chest(1)) {
                pattern("#########")
                layout { MenuLayout.chest(2) }
            }
        }
    }

    @Test
    fun `an interval outside what a menu can keep is refused when it is drawn`() {
        val broken = menu<Int>(MenuLayout.chest(1)) { tickEvery { -1 } }
        assertThrows<IllegalArgumentException> { FakeMenu(broken, 0, steve.player) }
    }
}
