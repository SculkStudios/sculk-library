package studio.sculk.packet

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.packet.spi.EntityLayout
import studio.sculk.packet.spi.PacketVerdict
import studio.sculk.testkit.FakeRuntime
import studio.sculk.version.MinecraftVersion
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What virtual entities and client blocks leave on a client and in their scopes, whatever a close or a world change interrupts. */
class StoreLifecycleTest {
    private val runtime = FakeRuntime().apply { start() }
    private val backend = RecordingBackend()
    private val packets = packetsOver(runtime, runtime.scope, backend)
    private val steve = UUID(0, 1)

    @AfterEach
    fun close() = runtime.close()

    @Test
    fun `an entity is never destroyed by id in a world it does not stand in`() {
        val entities = packets.entities(runtime.scope)
        backend.worlds[steve] = NETHER
        val hidden = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        val closed = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        assertTrue(hidden.hide(steve))
        closed.close()
        assertEquals(emptyList<ClientboundPacket>(), backend.sent)

        backend.worlds[steve] = OVERWORLD
        val left = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        backend.worlds[steve] = NETHER
        entities.close()
        assertTrue(left.isClosed)
        assertEquals(listOf<Class<*>>(SpawnEntity::class.java), backend.sent.map { it.javaClass })
    }

    @Test
    fun `changing one flag keeps the others on the client as a fresh spawn would show them`() {
        val version = MinecraftVersion.parse("26.3").getOrThrow()
        backend.worlds[steve] = OVERWORLD
        val invisible = EntityValues.of { set(EntityField.INVISIBLE, true) }
        val entity = packets.entities(runtime.scope).spawn("minecraft:armor_stand", OVERWORLD, HERE, invisible, listOf(steve))
        fun lastFlags() = EntityLayout.encode((backend.sent.last() as EntityMetadata).values, version).single().value

        entity.update(EntityValues.of { set(EntityField.GLOWING, true) })
        assertEquals(0x60.toByte(), lastFlags())
        backend.sink.chunkSent(steve, OVERWORLD, 0, 0)
        assertEquals(0x60.toByte(), lastFlags())
        entity.update(EntityValues.of { set(EntityField.GLOWING, false) })
        assertEquals(0x20.toByte(), lastFlags())
        entity.update(EntityValues.of { set(EntityField.SILENT, true) })
        assertEquals(listOf(EntityField.SILENT), (backend.sent.last() as EntityMetadata).values.fields)
    }

    @Test
    fun `a store closed by its scope or by hand is owned by nobody afterwards`() {
        // The first store registers the engine's one click guard, which stays.
        packets.entities(runtime.scope).close()
        val before = runtime.scope.resources.snapshot()
        repeat(3) {
            val session = runtime.scope.child("session")
            packets.entities(session)
            packets.blocks(session)
            session.close()
        }
        val byHand = runtime.scope.child("by hand")
        packets.entities(byHand).close()
        packets.blocks(byHand).close()
        assertEquals(0, byHand.resources.snapshot().resources)
        byHand.close()
        assertEquals(before.resources, runtime.scope.resources.snapshot().resources)
    }

    @Test
    fun `a spawn overtaken by its store closing leaves no entity behind`() {
        val entities = packets.entities(runtime.scope)
        backend.worlds[steve] = OVERWORLD
        backend.onNextId = entities::close
        assertThrows<IllegalStateException> { entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve)) }
        backend.sink.chunkSent(steve, OVERWORLD, 0, 0)
        assertEquals(emptyList<ClientboundPacket>(), backend.sent)
        assertTrue(entities.all.isEmpty())
    }

    @Test
    fun `client blocks sent while their store closes are restored afterwards`() {
        val blocks = packets.blocks(runtime.scope)
        val origin = BlockPosition(0, 64, 0)
        backend.worlds[steve] = OVERWORLD
        backend.onSend = blocks::close
        blocks.set(steve, OVERWORLD, origin, PacketBlock("minecraft:gold_block"))
        assertEquals(listOf<Any>(BlockChange(origin, PacketBlock("minecraft:gold_block")), "restored"), backend.client)
        assertNull(blocks.find(steve, OVERWORLD, origin))
    }

    @Test
    fun `a close the backend fails halfway still ends every entity and block and lets go of the store`() {
        packets.entities(runtime.scope).close()
        val before = runtime.scope.resources.snapshot().resources
        val entities = packets.entities(runtime.scope)
        val blocks = packets.blocks(runtime.scope)
        backend.worlds[steve] = OVERWORLD
        val ids = List(2) { entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve)).entityId }
        blocks.set(steve, OVERWORLD, BlockPosition(0, 64, 0), PacketBlock("minecraft:gold_block"))
        backend.client.clear()
        var failures = 0
        backend.onSend = {
            backend.onSend = {}
            failures++
            error("the connection refuses this packet")
        }
        entities.close()
        backend.onRestore = {
            failures++
            error("the region refuses this read")
        }
        blocks.close()
        assertEquals(2, failures)
        assertEquals(1, backend.sent.size, "the other entity is destroyed all the same")
        assertTrue(entities.all.isEmpty())
        assertEquals(before, runtime.scope.resources.snapshot().resources)
        ids.forEach { id ->
            val click = InteractEntity(id, InteractEntity.Action.ATTACK, null, sneaking = false)
            assertEquals(PacketVerdict.Keep, backend.sink.received(steve, click))
        }
    }

    @Test
    fun `two worlds' entities with one id are told apart by their world`() {
        backend.nextId = { 42 }
        val entities = packets.entities(runtime.scope)
        val here = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE)
        val there = entities.spawn("minecraft:armor_stand", NETHER, HERE)
        assertEquals(here, entities.byId(OVERWORLD, 42))
        assertEquals(there, entities.byId(NETHER, 42))
        here.close()
        assertNull(entities.byId(OVERWORLD, 42))
        assertEquals(there, entities.byId(NETHER, 42))
    }

    @Test
    fun `no block packet is decoded once the last client block is cleared or its viewer left`() {
        val blocks = packets.blocks(runtime.scope)
        val origin = BlockPosition(0, 64, 0)
        val gold = PacketBlock("minecraft:gold_block")
        fun decodes() = listOf(PacketType.BLOCK_CHANGE, PacketType.MULTI_BLOCK_CHANGE).map(backend.sink::wants).distinct().single()
        val endings = listOf(
            { blocks.clear(steve, OVERWORLD, origin) },
            { blocks.clear(steve, OVERWORLD) },
            { backend.sink.left(steve) },
        )
        for (end in endings) {
            blocks.set(steve, OVERWORLD, origin, gold)
            blocks.set(steve, NETHER, origin, gold)
            blocks.clear(steve, NETHER, origin)
            assertTrue(decodes())
            end()
            assertFalse(decodes())
        }
    }

    @Test
    fun `a click is matched while the entity is being sent to its viewers`() {
        backend.worlds[steve] = OVERWORLD
        val entity = packets.entities(runtime.scope).spawn("minecraft:interaction", OVERWORLD, HERE, viewers = listOf(steve))
        val click = InteractEntity(entity.entityId, InteractEntity.Action.ATTACK, null, sneaking = false)
        var duringSend: PacketVerdict? = null
        backend.onSend = {
            backend.onSend = {}
            // Another connection's thread, which must answer while this one still holds the entity for the send.
            val verdict = CompletableFuture.supplyAsync { backend.sink.received(steve, click) }
            duringSend = try {
                verdict.get(5, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                null
            }
        }
        entity.move(EntityPosition(1.0, 64.0, 0.0))
        assertEquals(PacketVerdict.Cancel, duringSend)
    }

    private companion object {
        val OVERWORLD = WorldKey("minecraft:overworld")
        val NETHER = WorldKey("minecraft:the_nether")
        val HERE = EntityPosition(0.0, 64.0, 0.0)
    }
}
