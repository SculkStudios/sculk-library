package studio.sculk.scene

import org.bukkit.entity.Interaction
import org.bukkit.entity.TextDisplay
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A scene's driver over a regionized server: which thread spawns what, and what survives a chunk, an entity or a scope going away. */
class PaperSceneTest {
    private val server = SceneServer()

    // Chunk 15 is the last of one region section and chunk 16 the first of the next.
    private val acrossRegions = scene {
        text("label", "Click")
        interaction("button", offset = Vec3(2f, 0f, 0f))
    }
    private val border = server.at(255.5)

    @AfterEach
    fun noFailures() {
        assertEquals(emptyList<String>(), server.failures)
        server.runtime.close()
    }

    @Test
    fun `an interaction offset into another region is spawned by that region`() {
        server.load(15)
        server.load(16)
        val scene = server.spawn(acrossRegions, border)
        server.settle()
        assertEquals(255.5, server.entities.getValue(server.all<TextDisplay>().single()).x)
        assertEquals(257.5, server.entities.getValue(server.all<Interaction>().single()).x)
        assertTrue(scene.isSpawned)
    }

    @Test
    fun `a node waits for the chunk it stands in, not for the anchor's`() {
        server.load(15)
        val scene = server.spawn(acrossRegions, border)
        server.settle()
        assertEquals(1, server.all<TextDisplay>().size)
        assertEquals(0, server.all<Interaction>().size)
        assertFalse(scene.isSpawned)

        server.load(16)
        server.settle()
        assertEquals(1, server.all<TextDisplay>().size)
        assertEquals(1, server.all<Interaction>().size)
        assertTrue(scene.isSpawned)

        server.unload(16)
        server.settle()
        assertFalse(scene.isSpawned)
        server.load(16)
        server.settle()
        assertTrue(scene.isSpawned)
    }

    @Test
    fun `closing a scene while a node is being removed still removes its entity`() {
        server.load(15)
        val scene = server.spawn(scene { text("label", "Click") }, border)
        server.settle()
        scene.update(SceneSpec.EMPTY)
        // One tick for the driver, which asks the entity's thread to remove it; that runs the tick after.
        server.runtime.executor.tick()
        assertEquals(1, server.entities.size)
        scene.close()
        server.settle()
        assertEquals(0, server.entities.size)
    }

    @Test
    fun `a waiting node follows a short move to a chunk that is already loaded`() {
        server.load(15)
        val scene = server.spawn(acrossRegions, border)
        server.settle()
        scene.move(Anchor.at(server.at(250.5)))
        server.settle()
        assertEquals(252.5, server.entities.getValue(server.all<Interaction>().single()).x)
        assertTrue(scene.isSpawned)
    }
}
