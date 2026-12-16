package studio.sculk.packet

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeRuntime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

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
        return entity
    }

    private fun task(work: () -> Unit) = object : SculkExecutor.Work {
        override fun run() = work()
    }

    /** Runs [work] on the viewer's own thread, behind what waits for it. */
    private fun asOwner(work: () -> Unit) {
        executor.schedule(ExecutionContext.Entity(player), 0, task(work))
        executor.tick()
    }

    private fun elsewhere(work: () -> Unit) {
        CompletableFuture.runAsync(work).get(5, TimeUnit.SECONDS)
    }

    private fun quit() {
        backend.sink.left(steve)
        backend.worlds -= steve
        backend.players -= steve
        backend.connections -= steve
    }

    private fun join(entity: FakeEntity = FakeEntity("Player Steve", steve)) {
        backend.worlds[steve] = OVERWORLD
        backend.players[steve] = entity
        backend.connections[steve] = Any()
    }

    /** A packet from any thread goes out at once when nothing waits for its viewer, so this fails for a line left behind. */
    private fun assertNothingWaits() {
        val before = backend.client.size
        packets.send(steve, GREETING, silently = true).getOrThrow()
        assertEquals(GREETING, backend.client.getOrNull(before), "something still waits for the viewer")
        backend.client.removeLast()
        backend.sentByOthers -= GREETING
    }

    @Test
    fun `every change made on another thread is sent on the viewer's, in order and in their world`() {
        val entity = shown()
        // Their own thread moves them the moment any other thread has read where they are.
        backend.afterWorldRead = { if (!backend.owns(steve)) backend.worlds[steve] = NETHER }
        val moved = EntityPosition(1.0, 64.0, 0.0)
        val glowing = EntityValues.of { set(EntityField.GLOWING, true) }
        entity.move(moved)
        entity.update(glowing)
        entity.hide(steve)
        entity.show(steve)
        entity.close()
        blocks.set(steve, OVERWORLD, ORIGIN, gold)
        blocks.clear(steve, OVERWORLD, ORIGIN)
        assertEquals(emptyList<Any>(), backend.client)
        executor.tick()
        val id = entity.entityId
        val expected = listOf(
            TeleportEntity(id, moved),
            EntityMetadata(id, glowing),
            DestroyEntities(listOf(id)),
            SpawnEntity(id, entity.uuid, "minecraft:armor_stand", moved),
            EntityMetadata(id, glowing),
            DestroyEntities(listOf(id)),
            "restored",
        )
        assertEquals(expected, backend.client)
        assertEquals(emptyList<Any>(), backend.sentByOthers)
        assertEquals(setOf<WorldKey?>(OVERWORLD), backend.sentIn.toSet())
        assertNothingWaits()
    }

    @Test
    fun `a removal still waiting when its viewer changes worlds is dropped`() {
        val entity = shown()
        entity.hide(steve)
        backend.worlds[steve] = NETHER
        executor.tick()
        assertEquals(emptyList<Any>(), backend.client)
        assertNothingWaits()
    }

    @Test
    fun `of the packets behind an entity only those about its world are dropped when the viewer leaves it`() {
        val entity = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        val profile = PlayerInfoRemove(listOf(entity.uuid))
        val team = ScoreboardTeam("npc", ScoreboardTeam.Action.REMOVE)
        val head = RotateHead(entity.entityId, 90f)
        val about = listOf(
            head,
            EntityEquipment(entity.entityId, mapOf(EntityEquipment.Slot.HEAD to PacketItem("helmet"))),
            BlockChange(ORIGIN, gold),
        )
        (about + profile + team).forEach { packets.send(steve, it, silently = true) }
        backend.worlds[steve] = NETHER
        executor.tick()
        assertEquals(listOf<Any>(profile, team), backend.client)

        backend.client.clear()
        backend.worlds[steve] = OVERWORLD
        entity.hide(steve)
        (about + profile + team).forEach { packets.send(steve, it, silently = true) }
        executor.tick()
        assertEquals(listOf<Any>(DestroyEntities(listOf(entity.entityId))) + about + profile + team, backend.client)
        assertEquals(emptyList<Any>(), backend.sentByOthers)
    }

    @Test
    fun `a viewer gets changes and the packets sent after them in the order they were asked for`() {
        val entity = shown()
        val head = RotateHead(entity.entityId, 90f)
        val turned = RotateHead(entity.entityId, 180f)
        // Ahead of the turn that empties the line, so the owner's own packet finds the others still waiting.
        executor.schedule(ExecutionContext.Entity(player), 0, task { packets.send(steve, turned, silently = true) })
        entity.hide(steve)
        entity.show(steve)
        packets.send(steve, head, silently = true)
        assertEquals(emptyList<Any>(), backend.client)
        executor.tick()
        assertEquals(listOf(DestroyEntities::class, SpawnEntity::class), backend.sent.take(2).map { it::class })
        assertEquals(listOf<Any>(head, turned), backend.sent.drop(2))
    }

    @Test
    fun `a packet that waits keeps the contents it was sent with`() {
        val entity = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        val ids = mutableListOf(1, 2)
        val uuids = mutableListOf(steve)
        val entries = mutableListOf("Steve")
        val changes = mutableMapOf(ORIGIN to gold)
        val items = mutableMapOf(EntityEquipment.Slot.HEAD to PacketItem("helmet"))
        val worn = mutableMapOf(EntityEquipment.Slot.FEET to PacketItem("boots"))
        packets.send(steve, DestroyEntities(ids), silently = true)
        packets.send(steve, PlayerInfoRemove(uuids), silently = true)
        packets.send(steve, ScoreboardTeam("npc", ScoreboardTeam.Action.CREATE, entries = entries), silently = true)
        packets.send(steve, MultiBlockChange(changes), silently = true)
        packets.send(steve, EntityEquipment(7, items), silently = true)
        entity.equip(worn)
        val set = mutableMapOf(ORIGIN to gold)
        blocks.set(steve, OVERWORLD, set)
        listOf(ids, uuids, entries).forEach { it.clear() }
        listOf(changes, items, worn, set).forEach { it.clear() }
        executor.tick()
        val expected = listOf<Any>(
            DestroyEntities(listOf(1, 2)),
            PlayerInfoRemove(listOf(steve)),
            ScoreboardTeam("npc", ScoreboardTeam.Action.CREATE, entries = listOf("Steve")),
            MultiBlockChange(mapOf(ORIGIN to gold)),
            EntityEquipment(7, mapOf(EntityEquipment.Slot.HEAD to PacketItem("helmet"))),
            EntityEquipment(entity.entityId, mapOf(EntityEquipment.Slot.FEET to PacketItem("boots"))),
            BlockChange(ORIGIN, gold),
        )
        assertEquals(expected, backend.client.drop(1))
    }

    @Test
    fun `what waits for one stay on the server never reaches the next, which gets its own`() {
        val entity = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        quit()
        assertTrue(entity.viewers.isEmpty())
        join()
        assertNothingWaits()
        entity.show(steve)
        executor.tick()
        assertEquals(listOf<Any>(SpawnEntity(entity.entityId, entity.uuid, "minecraft:armor_stand", HERE)), backend.client)
        assertEquals(emptyList<Any>(), backend.sentByOthers)
    }

    @Test
    fun `a sender overtaken by a quit leaves nothing behind, whether or not the viewer has rejoined`() {
        val entity = shown()
        for (rejoins in listOf(false, true)) {
            for (send in listOf({ entity.hide(steve) }, { packets.send(steve, GREETING, silently = true) })) {
                entity.hide(steve)
                entity.show(steve)
                // The sender has read whose connection it is for, and stands still while the viewer leaves.
                backend.afterConnectionRead = {
                    backend.afterConnectionRead = {}
                    quit()
                    if (rejoins) join()
                }
                send()
                if (!rejoins) join()
                assertNothingWaits()
                executor.tick()
                assertEquals(emptyList<Any>(), backend.client)
            }
        }
    }

    @Test
    fun `what waits for a player who was removed is dropped`() {
        val entity = shown()
        entity.hide(steve)
        executor.remove(player)
        assertNothingWaits()
        entity.show(steve)
        assertNothingWaits()
        assertEquals(emptyList<Any>(), backend.client)
    }

    @Test
    fun `a removal no task will send any more is sent by the owner that closes the plugin, and by nobody else`() {
        // With a block to restore as well, and with nothing but the waiting removal left to send.
        for ((owner, hasBlock) in listOf(true to true, true to false, false to true)) {
            val runtime = FakeRuntime(platform = FakeRuntime.folia()).apply { start() }
            val backend = RecordingBackend().apply {
                worlds[steve] = OVERWORLD
                players[steve] = player
            }
            val packets = packetsOver(runtime, runtime.scope, backend)
            val entity = packets.entities(runtime.scope).spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
            if (hasBlock) packets.blocks(runtime.scope).set(steve, OVERWORLD, ORIGIN, gold)
            backend.client.clear()
            backend.ownedBy = { false }
            runtime.executor.shutdown()
            entity.hide(steve)
            assertEquals(emptyList<Any>(), backend.client)
            backend.ownedBy = { owner }
            runtime.close()
            val expected = listOfNotNull(DestroyEntities(listOf(entity.entityId)), "restored".takeIf { hasBlock })
            assertEquals(if (owner) expected else emptyList(), backend.client)
        }
    }

    @Test
    fun `a change made by a guard of a waiting packet comes after all that waited before it`() {
        val entity = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, EntityValues.of { set(EntityField.GLOWING, true) })
        val other = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE)
        fun order(show: () -> Unit): List<Any> {
            backend.client.clear()
            backend.onSend = {
                backend.onSend = {}
                entity.hide(steve)
            }
            show()
            return backend.client.map { it::class }.also {
                entity.hide(steve)
                other.hide(steve)
                executor.tick()
            }
        }
        val expected = listOf<Any>(SpawnEntity::class, EntityMetadata::class, SpawnEntity::class, DestroyEntities::class)
        val waiting = order {
            entity.show(steve)
            other.show(steve)
            executor.tick()
        }
        assertEquals(expected, waiting)
        val direct = order { asOwner { sendingAfter(Any()) { listOf(entity, other).forEach { it.show(steve) } } } }
        assertEquals(expected, direct)
    }

    @Test
    fun `no packet is sent under the lock of its entity or store, on either path`() {
        val entity = shown()
        var asked = 0
        backend.onSend = {
            asked++
            elsewhere {
                entity.viewers
                blocks.clear(steve, NETHER)
            }
        }
        backend.onRestore = backend.onSend
        val changes = {
            entity.update(EntityValues.of { set(EntityField.GLOWING, true) })
            entity.equip(mapOf(EntityEquipment.Slot.HEAD to PacketItem("helmet")))
            blocks.set(steve, OVERWORLD, ORIGIN, gold)
            entity.hide(steve)
            entity.show(steve)
            blocks.set(steve, OVERWORLD, ORIGIN, gold)
            blocks.clear(steve, OVERWORLD, ORIGIN)
            Unit
        }
        asOwner(changes)
        assertEquals(9, asked)
        asked = 0
        changes()
        executor.tick()
        assertEquals(7, asked, "a block that was cleared while it waited is only restored")
    }

    @Test
    fun `a chunk sent while a spawn waits is followed by one spawn, as the entity is by then`() {
        val entity = entities.spawn("minecraft:armor_stand", OVERWORLD, HERE, viewers = listOf(steve))
        val glowing = EntityValues.of { set(EntityField.GLOWING, true) }
        val helmet = mapOf(EntityEquipment.Slot.HEAD to PacketItem("helmet"))
        executor.schedule(
            ExecutionContext.Entity(player),
            0,
            task {
                // The line's own turn came first: hidden and shown again, the entity waits behind this one.
                elsewhere {
                    entity.hide(steve)
                    entity.show(steve)
                }
                backend.client.clear()
                backend.sink.chunkSent(steve, OVERWORLD, 0, 0)
                assertEquals(emptyList<Any>(), backend.client)
                elsewhere {
                    entity.update(glowing)
                    entity.equip(helmet)
                }
            },
        )
        executor.tick(2)
        val id = entity.entityId
        val whole = listOf<Any>(
            SpawnEntity(id, entity.uuid, "minecraft:armor_stand", HERE),
            EntityMetadata(id, glowing),
            EntityEquipment(id, helmet),
        )
        assertEquals(listOf<Any>(DestroyEntities(listOf(id))) + whole, backend.client)

        backend.client.clear()
        asOwner { backend.sink.chunkSent(steve, OVERWORLD, 0, 0) }
        assertEquals(whole, backend.client)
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
        val GREETING = ScoreboardTeam("greeting", ScoreboardTeam.Action.REMOVE)
    }
}
