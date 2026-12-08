package studio.sculk.entity

import org.bukkit.Location
import org.bukkit.entity.Zombie
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.testkit.FakeRuntime
import studio.sculk.text.Text
import java.lang.reflect.Proxy

/** What `Entities` decides before it touches a server; `integration-tests/entity` covers the rest on real ones. */
class PaperEntitiesTest {
    // Any call means Entities reached for the server where it should have stopped first.
    private val plugin = Proxy.newProxyInstance(Plugin::class.java.classLoader, arrayOf(Plugin::class.java)) { _, method, _ ->
        error("Entities touched the plugin: ${method.name}")
    } as Plugin

    private fun entities(): Pair<FakeRuntime, Entities> {
        val runtime = FakeRuntime()
        runtime.start()
        return runtime to PaperEntities(runtime, plugin, Text.DEFAULT)
    }

    @Test
    fun `a location without a world is a programming error`() {
        val (runtime, entities) = entities()
        assertThrows<IllegalArgumentException> { runtime.executor.run { entities.spawn(entity<Zombie>(), Location(null, 0.0, 64.0, 0.0)) } }
    }

    @Test
    fun `handles belong to the runtime's scope unless the spawn names another`() {
        val (runtime, entities) = entities()
        assertTrue(entities.scope === runtime.scope.resources)
    }

    @Test
    fun `closing the runtime with nothing spawned registers and removes nothing`() {
        val (runtime, entities) = entities()
        runtime.close()
        assertTrue(entities.tracked.isEmpty())
        assertTrue(runtime.logged.errors.isEmpty(), "${runtime.logged.errors}")
    }
}
