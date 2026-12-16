package studio.sculk.npc.packets

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.npc.NpcClick
import studio.sculk.packet.Arm
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.DestroyEntities
import studio.sculk.packet.EntityEquipment
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityPose
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.EntityValues
import studio.sculk.packet.GuardFailure
import studio.sculk.packet.GuardedPacket
import studio.sculk.packet.InteractEntity
import studio.sculk.packet.Packet
import studio.sculk.packet.PacketHandle
import studio.sculk.packet.PacketItem
import studio.sculk.packet.PacketPriority
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.packet.PlayerInfoAdd
import studio.sculk.packet.PlayerInfoRemove
import studio.sculk.packet.ProfileTextures
import studio.sculk.packet.RotateEntity
import studio.sculk.packet.RotateHead
import studio.sculk.packet.ScoreboardTeam
import studio.sculk.packet.SkinParts
import studio.sculk.packet.SpawnEntity
import studio.sculk.packet.VirtualEntities
import studio.sculk.packet.VirtualEntity
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Packet NPCs over the fake connection: what each client receives, in which order, and what it never does. */
class NpcEngineTest {
    private val runtime = FakeRuntime().apply { start() }
    private val packets = FakePackets(runtime)
    private val world = WorldKey("minecraft:overworld")
    private val nether = WorldKey("minecraft:the_nether")
    private val steve = FakeEntity("Player Steve")
    private val alex = FakeEntity("Player Alex")
    private val clicks = CopyOnWriteArrayList<String>()
    private val rendered = CopyOnWriteArrayList<UUID>()
    private val worlds = HashMap<UUID, WorldKey>()
    private val waiting = CopyOnWriteArrayList<() -> Unit>()
    private val offline = HashSet<UUID>()
    private var afterWorldRead: () -> Unit = {}
    private var workLater = false
    private val host = object : NpcHost {
        override fun world(viewer: UUID): WorldKey = (worlds[viewer] ?: world).also { afterWorldRead() }

        override fun renderName(viewer: UUID, npc: UUID, never: () -> Unit, then: (Component?) -> Unit) {
            if (viewer in offline) return never()
            rendered += viewer
            val name = Component.text("Hi ${if (viewer == steve.id) "Steve" else "Alex"}")
            onViewer(viewer) { then(name) }
        }

        override fun onViewer(viewer: UUID, work: () -> Unit) {
            if (workLater) waiting += work else work()
        }

        override fun click(viewer: UUID, npc: UUID, button: NpcClick.Button) {
            clicks += "$button owned=${runtime.executor.owns(ExecutionContext.Entity(if (viewer == steve.id) steve else alex))}"
        }
    }
    private val engine = NpcEngine(packets, runtime.scope, 48.0, host)

    init {
        packets.join(steve, world)
        packets.join(alex, world)
    }

    @AfterEach
    fun close() = runtime.close()

    private fun body(
        name: Component? = Component.text("Guide"),
        description: Component? = null,
        look: Look? = null,
        pose: EntityPose = EntityPose.STANDING,
        equipment: Map<EntityEquipment.Slot, PacketItem> = emptyMap(),
    ) = NpcBody(
        UUID.randomUUID(),
        world,
        EntityPosition(0.5, 64.0, 0.5, 90f, 0f),
        pose,
        Arm.LEFT,
        ProfileTextures("dGV4dHVyZXM=", "sig"),
        equipment,
        name,
        description,
        namesPerViewer = false,
        collidable = false,
        look = look,
    )

    private fun received(viewer: UUID): List<ClientboundPacket> = packets.received(viewer).also { packets.clearReceived(viewer) }

    private fun tickAt(viewer: UUID, x: Double, z: Double, tick: Long = 0, name: Component? = Component.text("Guide")) =
        engine.tick(viewer, world, x, 65.62, z, tick) { name }

    @Test
    fun `a viewer in range gets the hidden entry, the team, the player and its equipment, in that order`() {
        val sword = PacketItem("sword")
        val npc = engine.draw(body(equipment = mapOf(EntityEquipment.Slot.MAIN_HAND to sword)))
        tickAt(steve.id, 10.0, 0.0)
        val sent = received(steve.id)
        assertEquals(PlayerInfoAdd(npc.uuid, npc.profileName, ProfileTextures("dGV4dHVyZXM=", "sig"), listed = false), sent[0])
        assertEquals(
            ScoreboardTeam(
                npc.teamName,
                ScoreboardTeam.Action.CREATE,
                prefix = Component.text("Guide"),
                entries = listOf(npc.profileName),
                collides = false,
            ),
            sent[1],
        )
        val spawn = sent[2] as SpawnEntity
        assertEquals("minecraft:player" to npc.uuid, spawn.entityType to spawn.uuid)
        val values = (sent[3] as EntityMetadata).values
        assertEquals(SkinParts.ALL, values.value(EntityField.SKIN_PARTS))
        assertEquals(Arm.LEFT, values.value(EntityField.MAIN_HAND))
        assertFalse(values.has(EntityField.POSE), "standing is the default and is not sent")
        assertEquals(EntityEquipment(npc.entityId, mapOf(EntityEquipment.Slot.MAIN_HAND to sword)), sent[4])
        assertEquals(5, sent.size)
        assertTrue(received(alex.id).isEmpty(), "a viewer who never came near gets nothing")
        packets.chunkSent(steve.id, world, 0, 0)
        assertEquals(sent.drop(2), received(steve.id), "a client that gets its chunk again gets the player as it was")
    }

    @Test
    fun `a profile name prints nothing, fits the protocol and is unique per NPC`() {
        val names = (1..50).map { engine.draw(body()).profileName }
        names.forEach { name ->
            assertEquals(PlayerInfoAdd.MAX_NAME, name.length)
            assertTrue(name.chunked(2).all { it[0] == '§' && it[1] in "0123456789abcdef" }, name)
        }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun `leaving the range or the world takes everything away, and coming back draws it again`() {
        val npc = engine.draw(body())
        tickAt(steve.id, 10.0, 0.0)
        received(steve.id)
        tickAt(steve.id, 50.0, 0.0)
        assertTrue(received(steve.id).isEmpty(), "a viewer just past the range keeps the NPC until the margin")
        tickAt(steve.id, 60.0, 0.0)
        assertEquals(
            listOf(
                DestroyEntities(listOf(npc.entityId)),
                PlayerInfoRemove(listOf(npc.uuid)),
                ScoreboardTeam(npc.teamName, ScoreboardTeam.Action.REMOVE),
            ),
            received(steve.id),
        )
        tickAt(steve.id, 10.0, 0.0)
        assertTrue(received(steve.id).first() is PlayerInfoAdd)
        engine.tick(steve.id, nether, 0.5, 64.0, 0.5, 0) { null }
        assertTrue(received(steve.id).any { it is PlayerInfoRemove }, "another world is out of range")
    }

    @Test
    fun `range is checked every few ticks, at once after a teleport, and heads turn in between`() {
        engine.draw(body(look = Look(8.0, 1)))
        tickAt(steve.id, 500.0, 0.0, tick = 0)
        tickAt(steve.id, 1.0, 0.0, tick = 1)
        assertTrue(received(steve.id).isEmpty(), "walking in between checks waits for the next one")
        tickAt(steve.id, 1.0, 0.0, tick = NpcEngine.VIEW_EVERY)
        assertTrue(received(steve.id).any { it is PlayerInfoAdd })
        tickAt(steve.id, 1.0, 3.0, tick = NpcEngine.VIEW_EVERY + 1)
        assertTrue(received(steve.id).any { it is RotateHead }, "heads turn on every tick")
        tickAt(alex.id, 500.0, 0.0, tick = 0)
        engine.recheck(alex.id)
        tickAt(alex.id, 1.0, 0.0, tick = 3)
        assertTrue(received(alex.id).any { it is PlayerInfoAdd }, "a teleport is checked at the next tick")
    }

    @Test
    fun `NPCs are found by where they stand, so a viewer far from all of them reaches none and one near any reaches it`() {
        val far = body().copy(position = EntityPosition(-1000.5, 64.0, 2000.5))
        val npc = engine.draw(far)
        engine.draw(body())
        tickAt(steve.id, -1010.0, 2010.0)
        assertEquals(listOf(npc.uuid), received(steve.id).filterIsInstance<PlayerInfoAdd>().map { it.uuid })
        tickAt(steve.id, -1100.0, 2010.0)
        assertTrue(received(steve.id).any { it is PlayerInfoRemove }, "a shown NPC is checked wherever the viewer went")
    }

    @Test
    fun `without a name the nametag is hidden rather than drawn empty`() {
        engine.draw(body(name = null))
        tickAt(steve.id, 1.0, 0.0, name = null)
        val team = received(steve.id).filterIsInstance<ScoreboardTeam>().single()
        assertFalse(team.nameTagVisible)
    }

    @Test
    fun `each viewer is named on their own and a refresh updates only the team prefix`() {
        val npc = engine.draw(body())
        engine.tick(steve.id, world, 1.0, 64.0, 0.0, 0) { Component.text("Hi Steve") }
        engine.tick(alex.id, world, 1.0, 64.0, 0.0, 0) { Component.text("Hi Alex") }
        assertEquals(Component.text("Hi Steve"), received(steve.id).filterIsInstance<ScoreboardTeam>().single().prefix)
        assertEquals(Component.text("Hi Alex"), received(alex.id).filterIsInstance<ScoreboardTeam>().single().prefix)
        npc.refreshNames()
        val update = received(steve.id).single() as ScoreboardTeam
        assertEquals(ScoreboardTeam.Action.UPDATE, update.action)
        assertEquals(Component.text("Hi Steve"), update.prefix)
        assertTrue(update.entries.isEmpty())
    }

    @Test
    fun `a viewer who comes back is named as they are named now`() {
        engine.draw(body())
        tickAt(steve.id, 1.0, 0.0, name = Component.text("Hi Steve"))
        tickAt(steve.id, 100.0, 0.0)
        received(steve.id)
        tickAt(steve.id, 1.0, 0.0, name = Component.text("Welcome back"))
        assertEquals(Component.text("Welcome back"), received(steve.id).filterIsInstance<ScoreboardTeam>().single().prefix)
    }

    @Test
    fun `a description is a text display above the player, shown and hidden with it`() {
        val npc = engine.draw(body(description = Component.text("Right-click me"), pose = EntityPose.CROUCHING))
        tickAt(steve.id, 1.0, 0.0)
        val spawns = received(steve.id).filterIsInstance<SpawnEntity>()
        assertEquals(listOf("minecraft:player", "minecraft:text_display"), spawns.map { it.entityType })
        assertEquals(64.0 + 1.5 + 0.2, spawns[1].position.y, 1e-9)
        npc.close()
        val gone = received(steve.id).filterIsInstance<DestroyEntities>().flatMap { it.entityIds }
        assertEquals(setOf(npc.entityId, spawns[1].entityId), gone.toSet())
    }

    @Test
    fun `the head follows each viewer separately and turns back when they walk away`() {
        val npc = engine.draw(body(look = Look(8.0, 2)))
        tickAt(steve.id, 0.5, 5.5, tick = 0)
        received(steve.id)
        tickAt(steve.id, 0.5, 5.5, tick = 1)
        assertTrue(received(steve.id).isEmpty(), "look-at waits for its period")
        tickAt(steve.id, 0.5, 5.5, tick = 2)
        val head = received(steve.id).filterIsInstance<RotateHead>().single()
        assertEquals(0f, head.headYaw, 0.01f, "a viewer due south is looked at with yaw 0")
        tickAt(steve.id, 0.5, 20.5, tick = 4)
        val back = received(steve.id).filterIsInstance<RotateEntity>().single()
        assertEquals(RotateEntity(npc.entityId, 90f, 0f), back)
        assertTrue(received(alex.id).isEmpty())
    }

    @Test
    fun `a viewer who stands still is not sent the same look again until a lost one has to be made up for`() {
        engine.draw(body(look = Look(8.0, 1)))
        tickAt(steve.id, 0.5, 5.5, tick = 0)
        tickAt(steve.id, 0.5, 5.5, tick = 1)
        assertEquals(1, received(steve.id).filterIsInstance<RotateHead>().size)
        for (tick in 2..NpcEngine.TURN_AGAIN) tickAt(steve.id, 0.5, 5.5, tick = tick)
        assertTrue(received(steve.id).isEmpty(), "nothing changed")
        tickAt(steve.id, 0.5, 5.5, tick = NpcEngine.TURN_AGAIN + 1)
        assertEquals(1, received(steve.id).filterIsInstance<RotateHead>().size)
        tickAt(steve.id, 3.5, 5.5, tick = NpcEngine.TURN_AGAIN + 2)
        assertEquals(1, received(steve.id).filterIsInstance<RotateHead>().size, "a step aside is followed at once")
    }

    @Test
    fun `a viewer who left the range and came back, or was shown the NPC anew, is looked at from the same spot again`() {
        engine.draw(body(look = Look(8.0, 1)))
        tickAt(steve.id, 0.5, 5.5, tick = 0)
        tickAt(steve.id, 0.5, 5.5, tick = 1)
        tickAt(steve.id, 0.5, 20.5, tick = 2)
        received(steve.id)
        tickAt(steve.id, 0.5, 5.5, tick = 3)
        assertEquals(1, received(steve.id).filterIsInstance<RotateHead>().size)
        engine.resync(steve.id)
        tickAt(steve.id, 0.5, 5.5, tick = 4)
        received(steve.id)
        tickAt(steve.id, 0.5, 5.5, tick = 6)
        assertEquals(1, received(steve.id).filterIsInstance<RotateHead>().size)
    }

    @Test
    fun `facing matches Minecraft's yaw and pitch`() {
        assertEquals(0f, NpcEngine.facing(0.0, 0.0, 0.0, 0.0, 0.0, 5.0).first, 0.01f)
        assertEquals(90f, NpcEngine.facing(0.0, 0.0, 0.0, -5.0, 0.0, 0.0).first, 0.01f)
        assertEquals(-90f, NpcEngine.facing(0.0, 0.0, 0.0, 5.0, 0.0, 0.0).first, 0.01f)
        assertEquals(-45f, NpcEngine.facing(0.0, 0.0, 0.0, 0.0, 5.0, 5.0).second, 0.01f)
    }

    @Test
    fun `a click is kept from the server and handled on the clicking viewer's thread, an off-hand use ignored`() {
        val npc = engine.draw(body())
        tickAt(steve.id, 1.0, 0.0)
        fun send(action: InteractEntity.Action, hand: InteractEntity.Hand?) =
            packets.clientSends(steve.id, InteractEntity(npc.entityId, action, hand, sneaking = false))
        assertNull(send(InteractEntity.Action.ATTACK, null))
        runtime.executor.tick()
        assertNull(send(InteractEntity.Action.INTERACT, InteractEntity.Hand.OFF_HAND))
        runtime.executor.tick()
        assertNull(send(InteractEntity.Action.INTERACT, InteractEntity.Hand.MAIN_HAND))
        runtime.executor.tick()
        assertEquals(listOf("LEFT owned=true", "RIGHT owned=true"), clicks)
    }

    @Test
    fun `a new skin draws the NPC again for its viewers, since a client reads skins only from a new entry`() {
        val npc = engine.draw(body())
        tickAt(steve.id, 1.0, 0.0)
        received(steve.id)
        npc.reskin(ProfileTextures("bmV3", null))
        val sent = received(steve.id)
        assertTrue(sent.indexOfFirst { it is PlayerInfoRemove } < sent.indexOfFirst { it is PlayerInfoAdd })
        assertEquals(ProfileTextures("bmV3", null), sent.filterIsInstance<PlayerInfoAdd>().single().textures)
        assertEquals(1, sent.count { it is ScoreboardTeam && it.action == ScoreboardTeam.Action.CREATE })
    }

    @Test
    fun `a new skin sends nothing of the NPC to a viewer who changed worlds, who gets it on coming back`() {
        val npc = engine.draw(body(equipment = mapOf(EntityEquipment.Slot.MAIN_HAND to PacketItem("sword"))))
        tickAt(steve.id, 1.0, 0.0)
        received(steve.id)
        workLater = true
        npc.reskin(ProfileTextures("bmV3", null))
        worlds[steve.id] = nether
        packets.moveTo(steve.id, nether)
        engine.recheck(steve.id)
        waiting.single()()
        val sent = received(steve.id)
        assertEquals(emptyList<ClientboundPacket>(), sent.filter { it is EntityEquipment || it is SpawnEntity || it is DestroyEntities })
        worlds[steve.id] = world
        packets.moveTo(steve.id, world)
        tickAt(steve.id, 1.0, 0.0)
        assertEquals(ProfileTextures("bmV3", null), received(steve.id).filterIsInstance<PlayerInfoAdd>().single().textures)
    }

    @Test
    fun `a respawn takes everything away so the next tick draws it fresh, and closing cleans every client`() {
        val npc = engine.draw(body())
        tickAt(steve.id, 1.0, 0.0)
        tickAt(alex.id, 1.0, 0.0)
        received(steve.id)
        received(alex.id)
        engine.resync(steve.id)
        assertTrue(received(steve.id).any { it is PlayerInfoRemove })
        engine.close()
        assertTrue(received(alex.id).any { it is ScoreboardTeam && it.action == ScoreboardTeam.Action.REMOVE })
        assertEquals(0, engine.drawnCount)
        assertTrue(npc.viewers.isEmpty())
    }

    @Test
    fun `a mannequin's name is rewritten per viewer, and a name rendered at once rides on the packet itself`() {
        engine.nameMannequin(UUID.randomUUID(), 42, world, Component.text("Shared"))
        val fromServer = EntityMetadata(42, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("Shared")) })
        val first = packets.serverSends(steve.id, fromServer) as EntityMetadata
        assertEquals(Component.text("Hi Steve"), first.values.value(EntityField.CUSTOM_NAME))
        assertEquals(listOf<ClientboundPacket>(first), received(steve.id), "the name takes no packet of its own")
        val again = packets.serverSends(steve.id, fromServer) as EntityMetadata
        assertEquals(Component.text("Hi Steve"), again.values.value(EntityField.CUSTOM_NAME))
        assertEquals(1, rendered.count { it == steve.id }, "a name renders once per viewer")
        val other = EntityMetadata(7, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("Zombie")) })
        assertEquals(other, packets.serverSends(alex.id, other))
    }

    @Test
    fun `a name rendered after its packet passed follows in one of its own`() {
        workLater = true
        engine.nameMannequin(UUID.randomUUID(), 42, world, Component.text("Shared"))
        val fromServer = EntityMetadata(42, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("Shared")) })
        packets.serverSends(steve.id, fromServer)
        assertEquals(listOf<ClientboundPacket>(fromServer), received(steve.id))
        waiting.single()()
        val name = (received(steve.id).single() as EntityMetadata).values.value(EntityField.CUSTOM_NAME)
        assertEquals(Component.text("Hi Steve"), name)
    }

    @Test
    fun `a mannequin's name is rendered again for a viewer who went to another world and back, or died`() {
        engine.nameMannequin(UUID.randomUUID(), 42, world, Component.text("Shared"))
        val fromServer = EntityMetadata(42, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("Shared")) })
        fun rendersOnPairing(): Int {
            rendered.clear()
            packets.serverSends(steve.id, fromServer)
            return rendered.size
        }
        assertEquals(1, rendersOnPairing())
        engine.leftWorld(steve.id, nether)
        assertEquals(0, rendersOnPairing(), "the mannequins of any other world keep their names")
        engine.leftWorld(steve.id, world)
        assertEquals(1, rendersOnPairing())
        engine.resync(steve.id)
        assertEquals(1, rendersOnPairing())
    }

    @Test
    fun `only the NPCs that look at a viewer take part in the ticks between two checks`() {
        repeat(3) { engine.draw(body()) }
        val turns = engine.draw(body(look = Look(10.0, 1)))
        tickAt(steve.id, 1.0, 0.0)
        assertEquals(setOf(turns), engine.turningFor(steve.id))
        received(steve.id)
        tickAt(steve.id, 2.0, 0.0, tick = 1)
        assertEquals(listOf(RotateHead::class, RotateEntity::class), received(steve.id).map { it::class })
        tickAt(steve.id, 500.0, 0.0, tick = NpcEngine.VIEW_EVERY)
        assertEquals(emptySet<Any>(), engine.turningFor(steve.id))
        tickAt(steve.id, 1.0, 0.0)
        engine.left(steve.id)
        assertEquals(emptySet<Any>(), engine.turningFor(steve.id))
    }

    @Test
    fun `an NPC or a name drawn while the engine closes is refused and leaves nothing drawn`() {
        for (names in listOf(false, true)) {
            lateinit var closing: NpcEngine
            // Closes from the last call a drawing makes before it is listed.
            val overtaken = object : Packets by packets {
                override fun entities(scope: SculkScope): VirtualEntities = object : VirtualEntities by packets.entities(scope) {
                    private val real = packets.entities(scope)

                    override fun spawn(
                        entityType: String,
                        world: WorldKey,
                        position: EntityPosition,
                        values: EntityValues,
                        viewers: Collection<UUID>,
                    ): VirtualEntity = real.spawn(entityType, world, position, values, viewers).also { closing.close() }
                }

                override fun <P : Packet> guardEntities(
                    type: PacketType<P>,
                    about: (viewer: UUID, entityId: Int) -> Boolean,
                    priority: PacketPriority,
                    onFailure: GuardFailure,
                    maxFailures: Int,
                    handler: (GuardedPacket<P>) -> Unit,
                ): PacketHandle = packets.guardEntities(type, about, priority, onFailure, maxFailures, handler).also { closing.close() }
            }
            closing = NpcEngine(overtaken, runtime.scope, 48.0, host)
            assertThrows<IllegalStateException> {
                if (names) closing.nameMannequin(UUID.randomUUID(), 42, world, null) else closing.draw(body())
            }
            assertEquals(0, closing.drawnCount)
            closing.tick(steve.id, world, 1.0, 65.62, 0.0, 0) { null }
            assertEquals(emptyList<ClientboundPacket>(), received(steve.id))
        }
    }

    @Test
    fun `two worlds' mannequins with one id are each named for the viewers in their own world, and one ends alone`() {
        val fromServer = EntityMetadata(42, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("Shared")) })
        fun nameFor(viewer: UUID) = (packets.serverSends(viewer, fromServer) as EntityMetadata).values.value(EntityField.CUSTOM_NAME)
        engine.nameMannequin(UUID.randomUUID(), 42, world, Component.text("Shared"))
        val other = engine.nameMannequin(UUID.randomUUID(), 42, nether, Component.text("Shared"))
        worlds[alex.id] = nether
        assertEquals(Component.text("Hi Steve"), nameFor(steve.id))
        assertEquals(Component.text("Hi Alex"), nameFor(alex.id))
        other.close()
        assertEquals(Component.text("Shared"), nameFor(alex.id))
        assertEquals(Component.text("Hi Steve"), nameFor(steve.id))
    }

    @Test
    fun `a viewer who left just as their name was asked for is named when they come back`() {
        engine.nameMannequin(UUID.randomUUID(), 42, world, Component.text("Shared"))
        val fromServer = EntityMetadata(42, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("Shared")) })
        // They leave once the packet's mannequin is found, and nobody is there to render for.
        afterWorldRead = {
            afterWorldRead = {}
            offline += steve.id
            engine.left(steve.id)
        }
        packets.serverSends(steve.id, fromServer)
        offline.clear()
        val named = packets.serverSends(steve.id, fromServer) as EntityMetadata
        assertEquals(Component.text("Hi Steve"), named.values.value(EntityField.CUSTOM_NAME))
    }

    @Test
    fun `a name asked for before a viewer left is not theirs after they rejoin`() {
        workLater = true
        engine.nameMannequin(UUID.randomUUID(), 42, world, Component.text("Shared"))
        packets.serverSends(steve.id, EntityMetadata(42, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("Shared")) }))
        engine.left(steve.id)
        received(steve.id)
        waiting.single()()
        assertTrue(received(steve.id).isEmpty())
    }

    @Test
    fun `a mannequin's name rendered after its viewer changed worlds is not sent to them`() {
        workLater = true
        engine.nameMannequin(UUID.randomUUID(), 42, world, Component.text("Shared"))
        packets.serverSends(steve.id, EntityMetadata(42, EntityValues.of { set(EntityField.CUSTOM_NAME, Component.text("Shared")) }))
        received(steve.id)
        worlds[steve.id] = nether
        waiting.single()()
        assertTrue(received(steve.id).isEmpty())
    }
}
