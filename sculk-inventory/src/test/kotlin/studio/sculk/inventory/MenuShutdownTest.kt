@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.inventory

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrThrow
import studio.sculk.item.item
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.paper.PaperExecutor
import studio.sculk.paper.PaperPlatformExtension
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.playerdata.testing.FakePlayerStore
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.RecordingLog
import kotlin.time.Duration.Companion.milliseconds

/** What open menus may still settle while the runtime that made them stops. */
class MenuShutdownTest {
    private val server = FakeServer.start()
    private val log = RecordingLog()
    private val runtime = paper()
    private val menus = Menus(runtime).apply { icon = { _, _, _ -> null } }
    private val steve = server.player("Steve")
    private val gem = item(Material.EMERALD)

    data class Profile(val coins: Int = 0)

    @AfterEach
    fun stop() {
        runtime.close()
        server.tick()
        server.close()
    }

    @Test
    fun `a stake is settled at shutdown in stores opened after the menus`() {
        val store = FakePlayerStore<Profile>()
        val profiles = FakePlayerData(runtime.scope, store) { Profile() }
        runBlocking { profiles.join(steve.id).getOrThrow() }
        var open = true
        var banked = 0
        runtime.scope.resources.onClose { open = false }
        val table = menu<Int>(MenuLayout.chest(1)) {
            render { }
            onLeave { stake, player, reason ->
                assertEquals(MenuLeaveReason.SHUT_DOWN, reason)
                profiles.update(player.uniqueId) { it.copy(coins = it.coins + stake) }
                runtime.scope.onClose {
                    delay(1.milliseconds)
                    check(open) { "the bank closed first" }
                    banked += stake
                }
            }
        }
        menus.show(steve.player, table, 10)
        server.tick()
        runtime.close()
        assertEquals(emptyList<String>(), server.logged)
        assertEquals(emptyList<String>(), log.errors.map { it.message })
        assertEquals(Profile(10), store.saved(steve.id))
        assertEquals(10, banked)
    }

    @Test
    fun `nothing opens once the menus have closed for shutdown`() {
        val left = mutableListOf<String>()
        fun tracked(name: String) = menu<Unit>(MenuLayout.chest(1)) {
            render { }
            onLeave { _, _, reason -> left += "$name $reason" }
        }
        menus.show(steve.player, tracked("open"))
        server.tick()
        val windows = server.inventories.size
        runtime.lifecycle.on(LifecyclePhase.STOPPING) {
            assertNull(steve.menu, "closed before the plugin's own shutdown actions registered later")
            menus.show(steve.player, tracked("late"))
        }
        runtime.close()
        server.tick()
        assertEquals(listOf("open SHUT_DOWN", "late SHUT_DOWN"), left)
        assertEquals(windows, server.inventories.size)
        assertNull(steve.menu)
    }

    @Test
    fun `a coroutine that asks again after every answer does not hold up the shutdown`() {
        var asks = 0
        val own = runtime.scope.execution.dispatcher(ExecutionContext.Entity(steve.player.ref))
        runtime.scope.launch(own, CoroutineStart.UNDISPATCHED) {
            // Bounded, so a menu that keeps answering fails the test rather than never ending it.
            while (asks < 1_000) {
                asks++
                menus.confirm(steve.player, "Sure?")
            }
        }
        server.tick()
        assertEquals(1, asks)
        runtime.close()
        assertEquals(1, asks)
    }

    @Test
    fun `work launched from a leave handler at shutdown is refused rather than dropped`() {
        var refused = false
        var click: MenuClick<Unit>? = null
        val shop = menu<Unit>(MenuLayout.chest(1)) {
            render { slot(0, gem) { click = this } }
            onLeave { _, _, _ ->
                assertThrows<IllegalStateException> { checkNotNull(click).launch { } }
                refused = true
            }
        }
        menus.show(steve.player, shop)
        server.tick()
        steve.click(0)
        runtime.close()
        assertTrue(refused, "${server.logged}")
    }

    // A real runtime over the fake server's schedulers; only the server's build information is supplied.
    private fun paper(): PaperRuntime {
        val platform = FakeRuntime.paper()
        val context = PaperPlatformExtension.Context::class.java.constructors.single().newInstance(server.plugin, platform, log, false)
        return PaperRuntime::class.java.constructors.single().newInstance(
            server.plugin,
            platform,
            PaperExecutor(server.plugin, "Fake", 4),
            log,
            false,
            emptyList<PaperPlatformExtension>(),
            context,
        ) as PaperRuntime
    }
}
