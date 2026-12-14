package studio.sculk.npc

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.capability.Capability
import studio.sculk.getOrThrow
import studio.sculk.npc.testing.FakeNpcDrawings
import studio.sculk.paper.PaperCapabilities
import studio.sculk.testkit.FakeRuntime
import studio.sculk.text.Text
import java.lang.reflect.Proxy

/** What `Npcs` decides before it touches a server; `integration-tests/npcs` covers the rest on real ones. */
class NpcsTest {
    // Any call means Npcs reached for the server where it should have stopped first.
    private val plugin = Proxy.newProxyInstance(Plugin::class.java.classLoader, arrayOf(Plugin::class.java)) { _, method, _ ->
        error("Npcs touched the plugin: ${method.name}")
    } as Plugin

    private fun npcs(mannequins: Boolean): Pair<FakeRuntime, Npcs> {
        val state = if (mannequins) Capability.Native(Unit) else Capability.Unavailable("added in Minecraft 1.21.11")
        val runtime = FakeRuntime { resolve(PaperCapabilities.MANNEQUINS, state) }
        runtime.start()
        return runtime to Npcs(runtime, plugin, Text.DEFAULT) { error("no adapter is loaded before a spawn reaches the world") }
    }

    @Test
    fun `without mannequins a spawn fails with UnsupportedCapability and touches nothing`() {
        val (runtime, npcs) = npcs(mannequins = false)
        assertFalse(npcs.isAvailable)
        val result = runtime.executor.run { npcs.spawn(Location(null, 0.0, 64.0, 0.0), npc { name("Guide") }) }
        val failure = result as SculkFailure.UnsupportedCapability
        assertEquals("NPCs", failure.capability)
        assertEquals("added in Minecraft 1.21.11", failure.reason)
        assertTrue(npcs.spawned.isEmpty())
    }

    @Test
    fun `a location without a world is a programming error`() {
        val (runtime, npcs) = npcs(mannequins = true)
        assertTrue(npcs.isAvailable)
        assertThrows<IllegalArgumentException> { runtime.executor.run { npcs.spawn(Location(null, 0.0, 64.0, 0.0), npc {}) } }
    }

    @Test
    fun `per-viewer names without drawings fail before anything is spawned`() {
        val (runtime, npcs) = npcs(mannequins = true)
        val spec = npc { nameFor { viewer -> NpcText("Hi <who>", mapOf("who" to viewer.name)) } }
        val result = runtime.executor.run { npcs.spawn(Location(null, 0.0, 64.0, 0.0), spec) }
        assertEquals("Per-viewer NPC names", (result as SculkFailure.UnsupportedCapability).capability)
        assertTrue(npcs.spawned.isEmpty())
    }

    // Answers every call with nothing, so registering a listener succeeds without a server.
    private fun <T> quiet(type: Class<T>): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            when {
                method.returnType.isInterface -> quiet(method.returnType)
                method.returnType == Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        },
    )

    @Test
    fun `with drawings a server without mannequins draws the NPC, rendered, and closing its scope ends the drawing`() {
        val runtime = FakeRuntime { resolve(PaperCapabilities.MANNEQUINS, Capability.Unavailable("added in Minecraft 1.21.9")) }
        runtime.start()
        val drawings = FakeNpcDrawings()
        val npcs = Npcs(runtime, quiet(Plugin::class.java), Text.DEFAULT, drawings) { error("no mannequin adapter on this server") }
        assertTrue(npcs.isAvailable)
        val scope = runtime.scope.resources.child("drawn")
        val at = Location(quiet(org.bukkit.World::class.java), 1.0, 64.0, 2.0, 90f, 0f)
        val spec = npc {
            name("<gold>Guide")
            description("Right-click me")
        }
        val npc = runtime.executor.run { npcs.spawn(at, spec, scope) }.let { (it as studio.sculk.SculkResult.Success).value }
        assertEquals(null, npc.entity)
        val drawn = drawings.drawn.single()
        assertEquals(npc.id, drawn.id)
        assertEquals("Guide", PlainTextComponentSerializer.plainText().serialize(requireNotNull(drawn.name)))
        assertEquals("Right-click me", PlainTextComponentSerializer.plainText().serialize(requireNotNull(drawn.description)))
        assertEquals(90f, drawn.location.yaw)
        scope.close()
        assertFalse(npc.isSpawned)
        assertTrue(drawings.drawings.single().isClosed)
        assertTrue(npcs.spawned.isEmpty())
        runtime.close()
    }

    @OptIn(studio.sculk.annotation.SculkExperimental::class)
    @Test
    fun `a spec-first spawn draws the same NPC, named in any order`() {
        val runtime = FakeRuntime { resolve(PaperCapabilities.MANNEQUINS, Capability.Unavailable("added in Minecraft 1.21.9")) }
        runtime.start()
        val drawings = FakeNpcDrawings()
        val npcs = Npcs(runtime, quiet(Plugin::class.java), Text.DEFAULT, drawings) { error("no mannequin adapter on this server") }
        val scope = runtime.scope.resources.child("drawn")
        val at = Location(quiet(org.bukkit.World::class.java), 1.0, 64.0, 2.0)
        val npc = runtime.executor.run { npcs.spawn(npc { name("Guide") }, at, scope) }.getOrThrow()
        val named = runtime.executor.run { npcs.spawn(at = at, spec = npc { name("Smith") }) }.getOrThrow()
        assertEquals(listOf(npc.id, named.id), drawings.drawn.map { it.id })
        scope.close()
        assertEquals(listOf(named), npcs.spawned.toList())
        runtime.close()
    }

    @Test
    fun `closing the runtime with nothing spawned registers and removes nothing`() {
        val (runtime, npcs) = npcs(mannequins = true)
        runtime.close()
        assertTrue(npcs.spawned.isEmpty())
        assertTrue(runtime.logged.errors.isEmpty(), "${runtime.logged.errors}")
    }
}
