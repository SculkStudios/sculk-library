package studio.sculk.scene

import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Interaction
import org.bukkit.entity.TextDisplay
import org.bukkit.event.entity.EntityRemoveEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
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
    fun `an entity found gone while its text is drawn again comes back`() {
        server.load(15)
        val scene = server.spawn(scene { text("label", "Click") }, border)
        server.settle()
        val first = server.all<TextDisplay>().single()
        server.gone(first, EntityRemoveEvent.Cause.PLUGIN, announce = false)
        scene.refresh()
        // Work abandoned with its entity resumes off the ticks, so there is a moment with nothing scheduled.
        server.runtime.executor.tickUntil { server.entities.isNotEmpty() && scene.isSpawned }
        assertNotEquals(first.uniqueId, server.all<TextDisplay>().single().uniqueId)
        assertTrue(scene.isSpawned)
    }

    @Test
    fun `a chunk that takes every entity with it is asked after once, not once for each`() {
        server.load(15)
        val scene = server.spawn(scene { repeat(50) { text("line$it", "Line $it") } }, border)
        server.settle()
        val before = server.chunkChecks
        server.unload(15)
        server.settle()
        assertEquals(1, server.chunkChecks - before)
        assertFalse(scene.isSpawned)
        server.load(15)
        server.settle()
        assertEquals(50, server.all<TextDisplay>().size)
        assertTrue(scene.isSpawned)
    }

    @Test
    fun `a scene that follows a moving entity while it waits asks each unloaded chunk once and recovers at once`() {
        server.load(15)
        val target = server.stand(server.at(250.5))
        val spec = scene {
            interaction("near", offset = Vec3(40f, 0f, 0f))
            interaction("far", offset = Vec3(80f, 0f, 0f))
        }
        val scene = server.spawn(spec, Anchor.following(target))
        server.runtime.executor.tick(10)
        assertEquals(2, server.chunkChecks)
        repeat(200) { step ->
            server.entities[target] = server.at(if (step % 2 == 0) 251.0 else 250.5)
            server.runtime.executor.tick()
        }
        assertEquals(2, server.chunkChecks)
        server.load(18)
        server.load(20)
        server.runtime.executor.tick(10)
        assertEquals(2, server.all<Interaction>().size)
        assertTrue(scene.isSpawned)
        scene.close()
    }

    @Test
    fun `a scene closed just as it starts to wait for a chunk is not kept waiting`() {
        // The driver reads the place on its way to registering the chunk; one close after each of those reads.
        var read: Int
        var closeAt = 0
        do {
            closeAt++
            read = 0
            var scene: PaperScene? = null
            val at = object : Location(server.world, 255.5, 64.0, 0.5) {
                override fun getWorld(): World? = super.getWorld().also {
                    val spawned = scene
                    if (spawned != null && ++read == closeAt) spawned.close()
                }
            }
            scene = server.spawn(acrossRegions, at)
            server.settle()
            scene.close()
            server.settle()
            assertEquals(emptySet<Any>(), server.awaited, "closed at read $closeAt")
        } while (read >= closeAt)
        assertTrue(closeAt > 2)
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
