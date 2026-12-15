package studio.sculk.packet

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WorldKey
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeRuntime

/** Entities and blocks changed from a thread that does not own the viewer, who may change worlds or leave at any moment. */
class ViewerThreadTest {
    private val runtime = FakeRuntime(platform = FakeRuntime.folia()).apply { start() }
    private val executor = runtime.executor
    private val backend = RecordingBackend()
    private val packets = packetsOver(runtime, runtime.scope, backend)
    private val entities = packets.entities(runtime.scope)
    private val blocks = packets.blocks(runtime.scope)
    private val player = FakeEntity("Player Steve")
    private val steve = player.id
    private val gold = PacketBlock("minecraft:gold_block")

    init {
        backend.worlds[steve] = OVERWORLD
        backend.players[steve] = player
        backend.ownedBy = { executor.owns(ExecutionContext.Entity(player)) }
    }

    @AfterEach
    fun close() = runtime.close()

    private fun shown(): VirtualEntity {
        val entity = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        executor.tick()
        backend.client.clear()
        backend.sentIn.clear()
        return entity
    }

    @Test
    fun `nothing about an entity reaches a viewer who changes worlds just as it is checked`() {
        val entity = shown()
        // The viewer's own thread moves them the moment any other thread has read where they are.
        backend.afterWorldRead = { if (!backend.owns(steve)) backend.worlds[steve] = NETHER }
        entity.move(EntityPosition(1.0, 64.0, 0.0))
        entity.update(EntityValues.of { set(EntityField.GLOWING, true) })
        entity.hide(steve)
        entity.show(steve)
        entity.close()
        blocks.set(steve, OVERWORLD, ORIGIN, gold)
        executor.tick()
        assertEquals(emptyList<WorldKey>(), backend.sentIn.filter { it != OVERWORLD })
    }

    @Test
    fun `a removal still waiting when its viewer changes worlds is dropped`() {
        val entity = shown()
        entity.hide(steve)
        backend.worlds[steve] = NETHER
        executor.tick()
        assertEquals(emptyList<Any>(), backend.client)
    }

    @Test
    fun `a viewer gets changes and the packets sent after them in the order they were asked for`() {
        val entity = shown()
        val head = RotateHead(entity.entityId, 90f)
        val turned = RotateHead(entity.entityId, 180f)
        entity.hide(steve)
        entity.show(steve)
        packets.send(steve, head, silently = true)
        assertEquals(emptyList<Any>(), backend.client)
        executor.run {
            runtime.scope.launch(runtime.scope.execution.dispatcher(ExecutionContext.Entity(player))) {
                packets.send(steve, turned, silently = true)
            }.join()
        }
        assertEquals(listOf(DestroyEntities::class, SpawnEntity::class), backend.sent.take(2).map { it::class })
        assertEquals(listOf<Any>(head, turned), backend.sent.drop(2))
    }

    @Test
    fun `what waits for a viewer who leaves never reaches them after they rejoin`() {
        val entity = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        backend.sink.left(steve)
        assertTrue(entity.viewers.isEmpty())
        executor.tick()
        assertEquals(emptyList<Any>(), backend.client)
    }

    @Test
    fun `an entity closed when no task runs any more is still destroyed`() {
        val entity = shown()
        executor.shutdown()
        entity.close()
        assertEquals(listOf<Any>(DestroyEntities(listOf(entity.entityId))), backend.client)
    }

    @Test
    fun `a client block cleared before it was sent is never sent`() {
        blocks.set(steve, OVERWORLD, ORIGIN, gold)
        blocks.clear(steve, OVERWORLD, ORIGIN)
        executor.tick()
        assertEquals(listOf<Any>("restored"), backend.client)
    }

    private companion object {
        val OVERWORLD = WorldKey("minecraft:overworld")
        val NETHER = WorldKey("minecraft:the_nether")
        val HERE = EntityPosition(0.0, 64.0, 0.0)
        val ORIGIN = BlockPosition(0, 64, 0)
    }
}
