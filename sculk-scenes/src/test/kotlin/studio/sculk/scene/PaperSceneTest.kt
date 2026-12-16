package studio.sculk.scene

import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.TextDisplay
import org.bukkit.event.entity.EntityRemoveEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.effect.Loop
import studio.sculk.effect.track
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.getOrThrow
import studio.sculk.paper.ref
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
        try {
            assertEquals(emptyList<String>(), server.failures)
        } finally {
            server.close()
        }
    }

    @Test
    fun `a cancelled display releases its attachment and stays missing until the next pass`() {
        server.load(15)
        server.cancelSpawn = true
        val scene = server.spawn(scene { text("label", "Hello", perViewer = true) }, border)
        server.settle()
        assertFalse(scene.isSpawned)
        assertEquals(0, server.attachments)
        assertTrue(server.failures.single().contains("spawn"))
        server.failures.clear()
        server.cancelSpawn = false
        scene.update(scene.spec)
        server.settle()
        assertTrue(scene.isSpawned)
        assertEquals(1, server.attachments)
    }

    @Test
    fun `a text drawn again per viewer renders only once its display is asked for it`() {
        server.load(15)
        val scene = server.spawn(scene { text("label", "Hello", perViewer = true) }, border)
        server.settle()
        server.watching = setOf(server.players.first().uniqueId)
        scene.refresh()
        server.settle()
        assertEquals(listOf(Component.text("Hello")), server.redrawn)

        // Their client loses the display just before the text would render.
        server.rendering = { server.watching = emptySet() }
        scene.refresh()
        server.settle()
        assertEquals(1, server.redrawn.size)
    }

    @Test
    fun `a failed attachment close cannot prevent the other closes or entity removals`() {
        server.load(15)
        val scene = server.spawn(scene { repeat(2) { text("line$it", "Hello", perViewer = true) } }, border)
        server.settle()
        server.failClose = true
        scene.close()
        server.settle()
        assertTrue(server.entities.isEmpty())
        assertEquals(0, server.attachments)
        assertEquals(2, server.failures.size)
        server.failures.clear()
    }

    @Test
    fun `a failed removal is retried before the next scene pass leaves the old node behind`() {
        server.load(15)
        val scene = server.spawn(scene { text("label", "Hello") }, border)
        server.settle()
        server.failRemove = true
        scene.update(SceneSpec.EMPTY)
        server.settle()
        assertTrue(server.failures.single().contains("remove failed"))
        server.failures.clear()
        scene.update(SceneSpec.EMPTY)
        server.settle()
        assertTrue(server.entities.isEmpty())
    }

    @Test
    fun `a pending display removal runs when disable owns the display before its next tick`() {
        server.load(15)
        val scene = server.spawn(scene { text("label", "Click") }, border)
        server.settle()
        val owner = ExecutionContext.Entity(server.entities.keys.single().ref)
        server.runtime.executor.schedule(
            owner,
            1,
            object : SculkExecutor.Work {
                override fun run() = server.runtime.close()
            },
        )
        scene.close()
        assertEquals(1, server.entities.size)
        server.runtime.executor.tick()
        assertTrue(server.entities.isEmpty())
    }

    @Test
    fun `closing while the last entity moves from live to leaving still finds it`() {
        server.load(15)
        val scene = server.spawn(scene { text("label", "Click") }, border)
        server.settle()
        val entity = server.entities.keys.single()

        @Suppress("UNCHECKED_CAST")
        val leaving = PaperScene::class.java.getDeclaredField("leaving").apply { isAccessible = true }
            .get(scene) as MutableMap<UUID, Entity>
        val live = object : ConcurrentHashMap<UUID, Entity>() {
            override val values: MutableCollection<Entity>
                get() {
                    val entries = super.values
                    fun transfer() {
                        leaving[entity.uniqueId] = entity
                        remove(entity.uniqueId)
                    }
                    return object : MutableCollection<Entity> by entries {
                        override val size get() = entries.size.also { transfer() }
                        override fun iterator(): MutableIterator<Entity> {
                            transfer()
                            return entries.iterator()
                        }
                    }
                }
        }
        live[entity.uniqueId] = entity
        PaperScene::class.java.getDeclaredField("live").apply { isAccessible = true }.set(scene, live)
        scene.close()
        server.settle()
        assertTrue(server.entities.isEmpty())
    }

    @Test
    fun `a short move before waiter registration recovers an offset already in a loaded chunk`() {
        server.load(15)
        val executor = server.runtime.executor
        var moved = false
        lateinit var target: Entity
        val at = object : Location(server.world, 255.5, 64.0, 0.5) {
            override fun getWorld(): World? = super.getWorld().also {
                if (!moved && executor.owns(ExecutionContext.Async)) {
                    moved = true
                    server.entities[target] = server.at(250.5)
                    executor.tick()
                }
            }
        }
        target = server.stand(at)
        val spec = scene { interaction("button", offset = Vec3(2f, 0f, 0f)) }
        val scene = server.spawn(spec, Anchor.following(target))
        executor.tick(12)
        assertTrue(moved)
        assertTrue(scene.isSpawned)
        assertEquals(252.5, server.entities.getValue(server.all<Interaction>().single()).x)
    }

    @Test
    fun `a later group failing leaves the first group visible after retrying the same request`() {
        server.load(15)
        server.load(16)
        server.refuseInteraction = true
        val scene = server.scenes.spawn(acrossRegions, Anchor.at(border), Visibility.only(server.players.first())).getOrThrow()
        server.settle()
        assertTrue(server.failures.single().contains("interaction failed"))
        server.failures.clear()
        assertFalse(scene.isSpawned)
        server.refuseInteraction = false
        scene.update(acrossRegions)
        server.settle()
        assertTrue(scene.isSpawned)
        assertEquals(server.entities.keys, server.shown)
    }

    @Test
    fun `a failure during the visibility pass is retried even when no slot is missing`() {
        server.load(15)
        server.failShow = true
        val spec = scene { text("label", "Hello") }
        val scene = server.scenes.spawn(spec, Anchor.at(border), Visibility.only(server.players.first())).getOrThrow()
        server.settle()
        assertTrue(server.failures.single().contains("show failed"))
        server.failures.clear()
        server.failShow = false
        scene.update(spec)
        server.settle()
        assertEquals(server.entities.keys, server.shown)
    }

    @Test
    fun `gliding past an unchanged missing chunk does no viewer lookups`() {
        server.load(15)
        val target = server.stand(border)
        val spec = scene {
            text("label", "Hi", perViewer = true)
            interaction("button", offset = Vec3(2f, 0f, 0f))
        }
        server.scenes.spawn(spec, Anchor.following(target), Visibility.only(server.players.map { it.uniqueId })).getOrThrow()
        server.runtime.executor.tick(20)
        assertEquals(3, server.shown.size)
        val reads = server.playerReads
        repeat(40) {
            server.entities[target] = server.at(if (it % 2 == 0) 255.0 else 255.5)
            server.runtime.executor.tick()
        }
        assertEquals(reads, server.playerReads)
    }

    @Test
    fun `a hundred jumps leave only the latest relocation to finish`() {
        server.load(15)
        server.load(18)
        val target = server.stand(border)
        val scene = server.spawn(scene { interaction("button") }, Anchor.following(target))
        server.runtime.executor.tick(10)
        repeat(100) {
            server.entities[target] = server.at(if (it % 2 == 0) 290.0 else 255.5)
            server.runtime.executor.tick()
        }
        server.runtime.executor.tick(16)
        val checks = server.chunkChecks
        server.runtime.executor.tick(16)
        assertEquals(checks, server.chunkChecks)
        assertTrue(scene.isSpawned)
        assertEquals(255.5, server.entities.getValue(server.all<Interaction>().single()).x)
    }

    @Test
    fun `obsolete fixed moves and repeated updates cost one move and one reconciliation`() {
        server.load(15)
        server.load(18)
        val spec = scene { text("label", "Hi", perViewer = true) }
        val scene = server.scenes.spawn(spec, Anchor.at(border), Visibility.only(server.players.first())).getOrThrow()
        server.settle()
        val before = server.playerReads
        repeat(101) {
            scene.move(Anchor.at(if (it % 2 == 0) server.at(290.0) else border))
            scene.update(spec)
        }
        server.runtime.executor.tick(16)
        assertEquals(290.0, server.entities.values.single().x)
        assertEquals(2, server.chunkChecks)
        assertTrue(server.playerReads - before <= 3)
    }

    @Test
    fun `a fast animation across viewer copies lets an update through within two frames`() {
        server.load(15)
        val spec = scene { text("label", "Hi", perViewer = true) }
        val scene = server.scenes.spawn(spec, Anchor.at(border), Visibility.only(server.players.map { it.uniqueId })).getOrThrow()
        server.settle()
        scene.animate(
            "label",
            track(Transform.INTERPOLATOR) {
                loop = Loop.PING_PONG
                at(0, Transform())
                at(1, Transform(translation = Vec3(0f, 1f, 0f)))
            },
            stepTicks = 1,
        )
        server.runtime.executor.tick(100)
        scene.update(spec.with { interaction("new") })
        server.runtime.executor.tick(18)
        assertEquals(1, server.all<Interaction>().size)
    }

    @Test
    fun `a changed value rewrites its own text once for each viewer and leaves the other texts alone`() {
        server.load(15)
        fun board(stored: Int) = scene {
            text("owner", "<owner>", perViewer = true) { value("owner", "<red>Alex") }
            text("stored", "Stored <stored>", perViewer = true) { value("stored", stored) }
            lines("info", listOf("Full at 9", "<stored> of 9"), perViewer = true) { value("stored", stored) }
        }
        val scene =
            server.scenes.spawn(board(1), Anchor.at(border), Visibility.only(server.players.take(2).map { it.uniqueId })).getOrThrow()
        server.settle()
        assertEquals(listOf("1 of 9", "<red>Alex", "Full at 9", "Stored 1").flatMap { listOf(it, it) }, server.written.sorted())
        server.written.clear()
        scene.update(board(1))
        server.settle()
        assertEquals(emptyList<String>(), server.written)
        scene.update(board(2))
        server.settle()
        assertEquals(listOf("2 of 9", "2 of 9", "Stored 2", "Stored 2"), server.written.sorted())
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
