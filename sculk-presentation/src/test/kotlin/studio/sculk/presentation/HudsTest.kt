@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginManager
import org.bukkit.scoreboard.Scoreboard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.LocalEventBus
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PlayerArrivals
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.RecordingLog
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.UUID

class HudsTest {
    private inline fun <reified T> stub(crossinline call: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> call(method.name) } as T

    private fun player(): Player {
        val id = UUID.randomUUID()
        return stub {
            when (it) {
                "getUniqueId" -> id
                "isOnline" -> true
                "sendActionBar" -> null
                else -> error(it)
            }
        }
    }

    private val alex = player()
    private val steve = player()
    private val manager = stub<PluginManager> { null }
    private val server = stub<Server> {
        when (it) {
            "getOnlinePlayers" -> listOf(alex, steve)
            "getPluginManager" -> manager
            else -> error(it)
        }
    }
    private val plugin = stub<Plugin> { if (it == "getName") "Test" else server }
    private val executor = FakeExecutor()
    private val log = RecordingLog()
    private val tasks = OwnerTasks(executor, log, "test", stopping = { false })
    private val main = stub<Scoreboard> { if (it == "getTeams") emptySet<Any>() else null }
    private val scope = ResourceScope.root("test")
    private val closes = mutableListOf<UUID>()
    private val boards = object : HudBoards {
        override fun attach(player: Player, redraw: () -> Unit): HudBoard = stub {
            if (it == "close") closes += player.uniqueId
            null
        }
    }
    private val events = LocalEventBus(SculkScope.root("events", executor) { throw it }) { _, failure -> throw failure }
    private val arrivals = PlayerArrivals(events, regionized = true) { emptyList() }
    private val huds = Huds(plugin, tasks, arrivals, scope, null, Text.DEFAULT, boards, names = NameBoards(tasks) { main })

    @Test
    fun `replacing rules retires their HUD once and leaves an independent HUD of the same layout alone`() {
        val a = hud { actionBar("A") }
        val b = hud { actionBar("B") }
        val first = huds.rules(hudRules { rule(a) { condition { it === alex } } }).getOrThrow()
        val manual = huds.show(steve, b).getOrThrow()
        executor.tick(2)
        val old = requireNotNull(huds.hud(alex))
        val second = huds.rules(hudRules { rule(b) { condition { false } } }).getOrThrow()
        executor.tick()
        assertFalse(old.isOpen)
        assertNull(huds.hud(alex))
        first.close()
        second.close()
        executor.tick()
        assertSame(manual, huds.hud(steve))
        assertEquals(listOf(alex.uniqueId), closes)
        assertEquals(emptyList<Any>(), log.errors)
    }

    @Test
    fun `a rule is asked again as a player enters another world on a server without Paper's event`() {
        var inArena = false
        val arena = hud { actionBar("Arena") }
        huds.rules(hudRules { rule(arena) { condition { inArena } } }).getOrThrow()
        executor.tick()
        executor.run { events.fire(EntityAddToWorldEvent(alex, world())) }
        inArena = true
        assertNull(huds.hud(alex))
        executor.run { events.fire(EntityAddToWorldEvent(alex, world())) }
        assertSame(arena, huds.hud(alex)?.layout)
        scope.close()
        assertEquals(0, events.handlers().size)
    }

    @Test
    fun `a message's own value wins over a registered placeholder of the same name`() {
        val registry = PlaceholderRegistry(SculkScope.root("placeholders", executor) { throw it })
        registry.global("shop:site") { "Shared" }
        registry.global("shop:other") { "Registered" }
        val text = Text.DEFAULT
        val own = text.placeholders(mapOf("shop_site" to "Local"))
        val resolver = registry.beneath(own, alex)
        assertEquals("Local Registered", plainText().serialize(text.render("<shop_site> <shop_other>", resolver)))
        assertEquals("Local", plainText().serialize(text.render("<shop_site>", null.beneath(own, alex))))
    }

    private fun world(): World {
        val id = UUID.randomUUID()
        return stub { if (it == "getUID") id else error(it) }
    }

    @Test
    fun `closing a replacement before its first check still removes the previous rules' HUDs`() {
        val rules = hudRules { rule(hud { actionBar("A") }) }
        val first = huds.rules(rules).getOrThrow()
        executor.tick()
        val second = huds.rules(rules).getOrThrow()
        first.close()
        executor.tick()
        requireNotNull(huds.hud(alex))
        val last = huds.rules(hudRules { rule(hud { actionBar("B") }) }).getOrThrow()
        last.close()
        second.close()
        executor.tick()
        assertNull(huds.hud(alex))
        assertNull(huds.hud(steve))
        assertEquals(2, closes.size)
        assertEquals(emptyList<Any>(), log.errors)
    }
}
