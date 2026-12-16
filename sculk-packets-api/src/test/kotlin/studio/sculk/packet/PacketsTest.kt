package studio.sculk.packet

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WorldKey
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.RecordingLog
import studio.sculk.time.SculkClock
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PacketsTest {
    private val runtime = FakeRuntime().apply { start() }
    private val packets = FakePackets(runtime)
    private val world = WorldKey("minecraft:overworld")
    private val nether = WorldKey("minecraft:the_nether")
    private val steve = FakeEntity("Player Steve")
    private val alex = FakeEntity("Player Alex")
    private val stone = PacketBlock("minecraft:stone")
    private val gold = PacketBlock("minecraft:gold_block")
    private val origin = BlockPosition(0, 64, 0)

    init {
        packets.join(steve, world)
        packets.join(alex, world)
    }

    @AfterEach
    fun close() = runtime.close()

    @Test
    fun `guards run from the lowest priority up and observers see what they decided`() {
        val order = CopyOnWriteArrayList<String>()
        packets.guard(PacketType.BLOCK_CHANGE, PacketPriority.HIGH) { order += "high saw ${it.packet.block}" }
        packets.guard(PacketType.BLOCK_CHANGE, PacketPriority.LOW) {
            order += "low"
            it.packet = BlockChange(it.packet.position, gold)
        }
        packets.observe(PacketType.BLOCK_CHANGE) { order += "observer saw ${it.packet.block}, cancelled ${it.cancelled}" }
        val arrived = packets.serverSends(steve.id, BlockChange(origin, stone))
        assertEquals(listOf("low", "high saw minecraft:gold_block", "observer saw minecraft:gold_block, cancelled false"), order)
        assertEquals(BlockChange(origin, gold), arrived)
    }

    @Test
    fun `a cancelled packet never arrives and an observer cannot let it through`() {
        packets.guard(PacketType.BLOCK_CHANGE) { it.cancelled = true }
        val refused = CopyOnWriteArrayList<Throwable>()
        packets.observe(PacketType.BLOCK_CHANGE) { event ->
            runCatching { (event as GuardedPacket<BlockChange>).cancelled = false }.exceptionOrNull()?.let(refused::add)
        }
        assertNull(packets.serverSends(steve.id, BlockChange(origin, stone)))
        assertTrue(packets.received(steve.id).isEmpty())
        assertInstanceOf(IllegalStateException::class.java, refused.single())
    }

    @Test
    fun `a guard may replace only a rewritable packet and only with one of the same type`() {
        val failures = CopyOnWriteArrayList<Throwable>()
        packets.guard(PacketType.DESTROY_ENTITIES, onFailure = GuardFailure.PASS) { it.packet = DestroyEntities(listOf(9)) }
        packets.guard(PacketType.CHAT_COMMAND) { event ->
            runCatching { event.packet = ChatCommand("other") }.exceptionOrNull()?.let(failures::add)
        }
        assertEquals(DestroyEntities(listOf(1)), packets.serverSends(steve.id, DestroyEntities(listOf(1))))
        assertEquals(ChatCommand("spawn", signed = true), packets.clientSends(steve.id, ChatCommand("spawn", signed = true)))
        assertEquals(1, failures.size)
        assertEquals(ChatCommand("other"), packets.clientSends(steve.id, ChatCommand("spawn")))
    }

    @Test
    fun `a replacement about another entity or other positions is refused and observers see the original`() {
        val refused = CopyOnWriteArrayList<Throwable>()
        val seen = CopyOnWriteArrayList<Packet>()
        val above = BlockPosition(0, 65, 0)
        fun <P : Packet> refuses(type: PacketType<P>, vararg edits: (P) -> P) {
            packets.guard(type) { event ->
                edits.forEach { edit -> runCatching { event.packet = edit(event.packet) }.exceptionOrNull()?.let(refused::add) }
            }
            packets.observe(type) { seen += it.packet }
        }
        refuses(PacketType.BLOCK_CHANGE, { it.copy(position = above) })
        refuses(
            PacketType.MULTI_BLOCK_CHANGE,
            { MultiBlockChange(it.changes - above) },
            { MultiBlockChange(it.changes + (BlockPosition(1, 64, 0) to gold)) },
        )
        refuses(PacketType.ENTITY_METADATA, { it.copy(entityId = 8) })
        refuses(PacketType.CHAT_COMMAND, { it.copy(signed = true) })
        val sent = listOf(
            BlockChange(origin, stone),
            MultiBlockChange(mapOf(origin to stone, above to stone)),
            EntityMetadata(7, EntityValues.of { set(EntityField.SILENT, true) }),
        )
        sent.forEach { assertEquals(it, packets.serverSends(steve.id, it)) }
        assertEquals(ChatCommand("spawn"), packets.clientSends(steve.id, ChatCommand("spawn")))
        assertEquals(sent + ChatCommand("spawn"), seen)
        assertEquals(5, refused.size)
        assertTrue(refused.all { it is IllegalStateException })
    }

    @Test
    fun `a failing guard passes the packet unchanged and is detached after its failures in a row`() {
        val handle = packets.guard(PacketType.BLOCK_CHANGE, maxFailures = 3) {
            it.packet = BlockChange(origin, gold)
            error("broken")
        }
        repeat(3) { assertEquals(BlockChange(origin, stone), packets.serverSends(steve.id, BlockChange(origin, stone))) }
        assertFalse(handle.isActive)
        assertEquals(1, runtime.logged.errors.size)
    }

    @Test
    fun `a guard failing on every other packet logs its first failure with the trace, then once a minute with a count`() {
        val clock = FakeClock()
        val runtime = FakeRuntime(clock = clock).apply { start() }
        val packets = FakePackets(runtime).apply { join(steve, world) }
        var calls = 0
        packets.guard(PacketType.BLOCK_CHANGE) { if (calls++ % 2 == 0) error("broken") }
        repeat(200) { packets.serverSends(steve.id, BlockChange(origin, stone)) }
        val first = runtime.logged.entries.filter { it.level == RecordingLog.Level.WARN }
        assertEquals(1, first.size, "one line for a hundred failures inside a minute")
        assertTrue(first.single().cause != null)
        clock.advance(1.minutes)
        packets.serverSends(steve.id, BlockChange(origin, stone))
        val warnings = runtime.logged.entries.filter { it.level == RecordingLog.Level.WARN }
        assertEquals(2, warnings.size)
        assertTrue("99 more times" in warnings.last().message, warnings.last().message)
        runtime.close()
    }

    @Test
    fun `a failing guard that protects drops the packet`() {
        packets.guard(PacketType.CHAT_COMMAND, onFailure = GuardFailure.DROP) { error("broken") }
        assertNull(packets.clientSends(steve.id, ChatCommand("op Steve")))
    }

    @Test
    fun `closing the scope detaches every handler`() {
        val scope = runtime.scope.child("feature")
        val scoped = FakePackets(runtime, scope)
        scoped.join(steve, world)
        val handle = scoped.guard(PacketType.BLOCK_CHANGE) { it.cancelled = true }
        scope.close()
        assertFalse(handle.isActive)
        assertEquals(BlockChange(origin, stone), scoped.serverSends(steve.id, BlockChange(origin, stone)))
    }

    @Test
    fun `a virtual entity reaches only its viewers in its world, spawned with its values`() {
        val name = Component.text("Hello")
        val entity = packets.entities(runtime.scope).spawn(
            "minecraft:armor_stand",
            world,
            EntityPosition(1.5, 64.0, 1.5),
            EntityValues.of { set(EntityField.CUSTOM_NAME, name) },
            listOf(steve.id),
        )
        val sent = packets.received(steve.id)
        assertEquals(SpawnEntity(entity.entityId, entity.uuid, "minecraft:armor_stand", EntityPosition(1.5, 64.0, 1.5)), sent[0])
        assertEquals(EntityMetadata(entity.entityId, EntityValues.of { set(EntityField.CUSTOM_NAME, name) }), sent[1])
        assertTrue(packets.received(alex.id).isEmpty())

        packets.moveTo(alex.id, nether)
        entity.show(alex.id)
        assertTrue(packets.received(alex.id).isEmpty())
        packets.moveTo(alex.id, world)
        packets.chunkSent(alex.id, world, 0, 0)
        assertInstanceOf(SpawnEntity::class.java, packets.received(alex.id).first())
    }

    @Test
    fun `moves and updates reach viewers, and hiding and closing destroy the entity and release its id`() {
        val entities = packets.entities(runtime.scope)
        val entity = entities.spawn("minecraft:armor_stand", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id, alex.id))
        packets.clearReceived(steve.id)
        entity.move(EntityPosition(3.0, 65.0, 0.0))
        entity.update(EntityValues.of { set(EntityField.GLOWING, true) })
        assertEquals(
            listOf(
                TeleportEntity(entity.entityId, EntityPosition(3.0, 65.0, 0.0)),
                EntityMetadata(entity.entityId, EntityValues.of { set(EntityField.GLOWING, true) }),
            ),
            packets.received(steve.id),
        )
        assertTrue(entity.hide(alex.id))
        assertEquals(DestroyEntities(listOf(entity.entityId)), packets.received(alex.id).last())
        entities.close()
        assertEquals(DestroyEntities(listOf(entity.entityId)), packets.received(steve.id).last())
        assertTrue(entity.isClosed)
        assertNull(entities.byId(entity.entityId))
        assertThrows<IllegalStateException> { entities.spawn("minecraft:armor_stand", world, EntityPosition(0.0, 0.0, 0.0)) }
    }

    @Test
    fun `a click on a virtual entity is kept from the server and handled on the viewer's own context`() {
        val entity = packets.entities(
            runtime.scope,
        ).spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id))
        val clicks = CopyOnWriteArrayList<String>()
        entity.onClick { click -> clicks += "${click.action} owned=${runtime.executor.owns(ExecutionContext.Entity(steve))}" }
        val click = InteractEntity(entity.entityId, InteractEntity.Action.INTERACT, InteractEntity.Hand.MAIN_HAND, sneaking = false)
        assertNull(packets.clientSends(steve.id, click))
        assertEquals(click, packets.clientSends(alex.id, click))
        runtime.executor.tick()
        assertEquals(listOf("INTERACT owned=true"), clicks)
    }

    @Test
    fun `one right click that arrives as interact-at then interact fires the handler once, and attacks are never merged`() {
        val clock = FakeClock()
        val runtime = FakeRuntime(clock = clock).apply { start() }
        val packets = FakePackets(runtime).apply { join(steve, world) }
        val entity = packets.entities(runtime.scope).spawn(
            "minecraft:interaction",
            world,
            EntityPosition(0.0, 64.0, 0.0),
            viewers = listOf(steve.id),
        )
        val clicks = CopyOnWriteArrayList<InteractEntity.Action>()
        entity.onClick { clicks += it.action }
        val hand = InteractEntity.Hand.MAIN_HAND

        // Each click is handled before the next arrives, as one tick apart; this test is about merging, not about waiting clicks.
        fun send(action: InteractEntity.Action) {
            packets.clientSends(
                steve.id,
                InteractEntity(entity.entityId, action, if (action == InteractEntity.Action.ATTACK) null else hand, sneaking = false),
            )
            runtime.executor.tick()
        }

        send(InteractEntity.Action.INTERACT_AT)
        send(InteractEntity.Action.INTERACT)
        send(InteractEntity.Action.ATTACK)
        send(InteractEntity.Action.ATTACK)
        clock.advanceTicks(10)
        send(InteractEntity.Action.INTERACT_AT)
        runtime.close()

        assertEquals(
            listOf(
                InteractEntity.Action.INTERACT_AT,
                InteractEntity.Action.ATTACK,
                InteractEntity.Action.ATTACK,
                InteractEntity.Action.INTERACT_AT,
            ),
            clicks,
        )
    }

    @Test
    fun `a flood of clicks schedules one task per entity and kicks the viewer, without waiting for the server`() {
        val entity = packets.entities(
            runtime.scope,
        ).spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id))
        val clicks = CopyOnWriteArrayList<VirtualClick>()
        entity.onClick { clicks += it }
        val attack = InteractEntity(entity.entityId, InteractEntity.Action.ATTACK, null, sneaking = false)
        repeat(1_000) { assertNull(packets.clientSends(steve.id, attack)) }
        runtime.executor.tick()
        assertEquals(1, clicks.size, "one click waited for the viewer's thread; the rest were dropped on arrival")
        assertTrue(packets.kickReason(steve.id) != null, "a viewer flooding far past the limit is kicked")
    }

    @Test
    fun `clicks beyond about twenty a second are dropped and the allowance refills with time`() {
        val clock = FakeClock()
        val runtime = FakeRuntime(clock = clock).apply { start() }
        val packets = FakePackets(runtime).apply { join(steve, world) }
        val entity = packets.entities(
            runtime.scope,
        ).spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id))
        var clicks = 0
        entity.onClick { clicks++ }
        val attack = InteractEntity(entity.entityId, InteractEntity.Action.ATTACK, null, sneaking = false)
        fun click() {
            packets.clientSends(steve.id, attack)
            runtime.executor.tick()
        }
        repeat(25) { click() }
        assertEquals(20, clicks)
        clock.advance(1.seconds)
        click()
        assertEquals(21, clicks)
        assertNull(packets.kickReason(steve.id))
        runtime.close()
    }

    @Test
    fun `a click overtaken by its viewer's quit takes nothing from what they may click once they are back`() {
        val start = FakeClock()
        var beforeAdmission: () -> Unit = {}
        val clock = object : SculkClock by start {
            override fun monotonicNanos(): Long = start.monotonicNanos().also { beforeAdmission() }
        }
        val runtime = FakeRuntime(clock = clock).apply { start() }
        val packets = FakePackets(runtime).apply { join(steve, world) }
        val entity = packets.entities(
            runtime.scope,
        ).spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id))
        var clicks = 0
        entity.onClick { clicks++ }
        val attack = InteractEntity(entity.entityId, InteractEntity.Action.ATTACK, null, sneaking = false)
        beforeAdmission = {
            beforeAdmission = {}
            packets.leave(steve.id)
        }
        packets.clientSends(steve.id, attack)
        packets.join(steve, world)
        entity.show(steve.id)
        repeat(20) {
            packets.clientSends(steve.id, attack)
            runtime.executor.tick()
        }
        assertEquals(20, clicks)
        runtime.close()
    }

    @Test
    fun `a click from beyond the viewer's reach is dropped unless the entity opts out`() {
        val entities = packets.entities(runtime.scope)
        val near = entities.spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id))
        val far = entities.spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 30.0), viewers = listOf(steve.id))
        val clicks = CopyOnWriteArrayList<String>()
        near.onClick { clicks += "near" }
        far.onClick(checkReach = false) { clicks += "far" }
        fun click(entity: VirtualEntity) {
            packets.clientSends(steve.id, InteractEntity(entity.entityId, InteractEntity.Action.ATTACK, null, sneaking = false))
            runtime.executor.tick()
        }

        packets.place(steve.id, EntityPosition(0.0, 65.62, 10.0), range = 3.0)
        click(near)
        click(far)
        packets.place(steve.id, EntityPosition(0.0, 65.62, 5.0), range = 3.0)
        click(near)
        packets.moveTo(steve.id, nether)
        click(near)
        assertEquals(listOf("far", "near"), clicks)
    }

    @Test
    fun `a click still waiting when its entity is hidden or closed is never handled`() {
        val entities = packets.entities(runtime.scope)
        val hidden = entities.spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id))
        val closed = entities.spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id))
        val clicks = CopyOnWriteArrayList<VirtualClick>()
        listOf(hidden, closed).forEach { entity ->
            entity.onClick { clicks += it }
            packets.clientSends(steve.id, InteractEntity(entity.entityId, InteractEntity.Action.ATTACK, null, sneaking = false))
        }
        hidden.hide(steve.id)
        closed.close()
        runtime.executor.tick()
        assertEquals(emptyList<VirtualClick>(), clicks)
    }

    @Test
    fun `a click belongs to the showing it was made in, and to the viewer's world`() {
        val entity = packets.entities(runtime.scope)
            .spawn("minecraft:interaction", world, EntityPosition(0.0, 64.0, 0.0), viewers = listOf(steve.id))
        val clicks = CopyOnWriteArrayList<InteractEntity.Action>()
        entity.onClick(checkReach = false) { clicks += it.action }
        fun click(action: InteractEntity.Action) = packets.clientSends(
            steve.id,
            InteractEntity(
                entity.entityId,
                action,
                InteractEntity.Hand.MAIN_HAND.takeIf { action != InteractEntity.Action.ATTACK },
                sneaking = false,
            ),
        )

        click(InteractEntity.Action.ATTACK)
        entity.hide(steve.id)
        entity.show(steve.id)
        runtime.executor.tick()
        assertEquals(emptyList<InteractEntity.Action>(), clicks)

        click(InteractEntity.Action.ATTACK)
        entity.hide(steve.id)
        entity.show(steve.id)
        click(InteractEntity.Action.INTERACT)
        runtime.executor.tick()
        assertEquals(listOf(InteractEntity.Action.INTERACT), clicks, "an earlier showing's click holds up no new one")

        click(InteractEntity.Action.ATTACK)
        packets.moveTo(steve.id, nether)
        runtime.executor.tick()
        assertEquals(1, clicks.size)
    }

    @Test
    fun `display fields are refused on entities that have none`() {
        val entities = packets.entities(runtime.scope)
        assertThrows<IllegalArgumentException> {
            entities.spawn(
                "minecraft:armor_stand",
                world,
                EntityPosition(0.0, 0.0, 0.0),
                EntityValues.of {
                    set(EntityField.TEXT, Component.text("x"))
                },
            )
        }
        val display = entities.spawn("minecraft:text_display", world, EntityPosition(0.0, 0.0, 0.0))
        display.update(EntityValues.of { set(EntityField.BILLBOARD, Billboard.CENTER) })
        assertEquals(Billboard.CENTER, display.values.value(EntityField.BILLBOARD))
    }

    @Test
    fun `a client block survives the server's own updates and chunk sends until it is cleared`() {
        val blocks = packets.blocks(runtime.scope)
        blocks.set(steve.id, world, origin, gold)
        assertEquals(BlockChange(origin, gold), packets.received(steve.id).last())
        assertEquals(BlockChange(origin, gold), packets.serverSends(steve.id, BlockChange(origin, stone)))
        assertEquals(BlockChange(origin, stone), packets.serverSends(alex.id, BlockChange(origin, stone)))
        val elsewhere = BlockPosition(1, 64, 0)
        assertEquals(
            MultiBlockChange(mapOf(origin to gold, elsewhere to stone)),
            packets.serverSends(steve.id, MultiBlockChange(mapOf(origin to stone, elsewhere to stone))),
        )
        packets.clearReceived(steve.id)
        packets.chunkSent(steve.id, world, 0, 0)
        assertEquals(listOf(BlockChange(origin, gold)), packets.received(steve.id))
        assertTrue(blocks.clear(steve.id, world, origin))
        assertEquals(listOf(origin), packets.restored(steve.id))
        assertEquals(BlockChange(origin, stone), packets.serverSends(steve.id, BlockChange(origin, stone)))
    }

    @Test
    fun `a chunk send redraws only the virtual entities and client blocks in that chunk, following moves`() {
        val entity = packets.entities(
            runtime.scope,
        ).spawn("minecraft:armor_stand", world, EntityPosition(1.5, 64.0, 1.5), viewers = listOf(steve.id))
        val blocks = packets.blocks(runtime.scope)
        val far = BlockPosition(40, 64, -20)
        blocks.set(steve.id, world, mapOf(origin to gold, far to gold))
        entity.move(EntityPosition(33.0, 64.0, -17.0))
        packets.clearReceived(steve.id)
        packets.chunkSent(steve.id, world, 0, 0)
        assertEquals(listOf(BlockChange(origin, gold)), packets.received(steve.id), "the entity left chunk 0, 0")
        packets.clearReceived(steve.id)
        packets.chunkSent(steve.id, world, 2, -2)
        assertEquals(setOf(SpawnEntity::class.java, BlockChange::class.java), packets.received(steve.id).map { it.javaClass }.toSet())
        assertTrue(blocks.clear(steve.id, world, far))
        entity.close()
        packets.clearReceived(steve.id)
        packets.chunkSent(steve.id, world, 2, -2)
        assertTrue(packets.received(steve.id).isEmpty())
    }

    @Test
    fun `closing client blocks restores the real blocks for every viewer`() {
        val blocks = packets.blocks(runtime.scope)
        blocks.set(steve.id, world, mapOf(origin to gold, BlockPosition(0, 65, 0) to gold))
        blocks.close()
        assertEquals(setOf(origin, BlockPosition(0, 65, 0)), packets.restored(steve.id).toSet())
        assertThrows<IllegalStateException> { blocks.set(steve.id, world, origin, gold) }
    }

    @Test
    fun `a viewer who is not online cannot be sent to, and the fake refuses a protocol it was not given`() {
        val nobody = FakeEntity("Player Nobody")
        assertInstanceOf(SculkFailure.InvalidInput::class.java, packets.send(nobody.id, DestroyEntities(listOf(1))))
        assertThrows<UnsupportedOperationException> { packets.protocolVersion(steve.id) }
        packets.join(alex, world, protocolVersion = 775)
        assertEquals(775, packets.protocolVersion(alex.id).let { (it as studio.sculk.SculkResult.Success).value })
    }

    @Test
    fun `without a backend on the class path packets are an unsupported capability naming each candidate`() {
        val result = studio.sculk.packet.packets(runtime)
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, result)
        val reason = (result as SculkFailure.UnsupportedCapability).reason
        assertTrue("PacketEventsProvider" in reason && "ProtocolLibProvider" in reason, reason)
    }

    @Test
    fun `a block state must be namespaced and may carry properties`() {
        PacketBlock("minecraft:oak_stairs[facing=east,half=top]")
        assertThrows<IllegalArgumentException> { PacketBlock("stone") }
    }
}
