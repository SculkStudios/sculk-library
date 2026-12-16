package studio.sculk.npc

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkInternal
import studio.sculk.capability.Capability
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.paper.PaperCapabilities
import studio.sculk.paper.PaperExecutor
import studio.sculk.paper.PaperPlatformExtension
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import studio.sculk.runtime.AbstractSculkRuntime
import studio.sculk.runtime.SculkRuntime
import studio.sculk.testkit.FakeRuntime
import studio.sculk.text.Text
import studio.sculk.world.BlockBox
import studio.sculk.world.BlockEdits
import studio.sculk.world.ChunkArea
import studio.sculk.world.WorldKeys
import studio.sculk.world.Worlds
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Every way an NPC ends takes its mannequin out of the world once and gives its chunk back once, on a regionized server. */
@OptIn(SculkInternal::class)
class NpcRemovalTest {
    private val runtime = FakeRuntime(platform = FakeRuntime.folia()) { resolve(PaperCapabilities.MANNEQUINS, Capability.Native(Unit)) }
        .apply { start() }
    private val executor = runtime.executor
    private val listeners = mutableListOf<Listener>()
    private val tickets = mutableSetOf<Pair<Any?, Any?>>()
    private var ticketRemovals = 0
    private var refusingTickets = false
    private var paperOwner = false
    private var writing: () -> Unit = {}
    private var cancelSpawn = false
    private var failRemoval = false
    private var naming: (() -> NpcDrawing)? = null
    private var closingRegions = false

    // A server that stops while a region task is handed over: the runtime retires the task and the scheduler refuses it.
    private val stopping = object : SculkExecutor by executor {
        override fun schedule(context: ExecutionContext, delayTicks: Int, work: SculkExecutor.Work): SculkHandle {
            if (!closingRegions || context !is ExecutionContext.Region) return executor.schedule(context, delayTicks, work)
            work.retired()
            throw IllegalStateException("the plugin is disabled")
        }
    }
    private val scope = SculkScope.root("npcs", stopping) { throw it }
    private val standing = mutableSetOf<Entity>()
    private val world: World = fake(World::class.java) { _, method, args ->
        when (method) {
            "getUID" -> UUID(0, 1)

            "getKey" -> NamespacedKey.minecraft("overworld")

            "isChunkLoaded" -> true

            "getMinHeight" -> 0

            "getMaxHeight" -> 256

            "getBlockAt" -> fake(Block::class.java) { _, op, _ ->
                if (op == "setBlockData") writing()
                null
            }

            "getChunkAtAsync" -> CompletableFuture.completedFuture(null)

            "addPluginChunkTicket" -> {
                if (refusingTickets) throw IllegalStateException("no ticket now")
                tickets.add(args[0] to args[1])
            }

            "removePluginChunkTicket" -> tickets.remove(args[0] to args[1]).also { ticketRemovals++ }

            else -> null
        }
    }
    private val manager: PluginManager = fake(PluginManager::class.java) { _, method, args ->
        if (method == "registerEvents") listeners += args[0] as Listener
        null
    }
    private val server: Server = fake(Server::class.java) { _, method, _ ->
        when (method) {
            "getPluginManager" -> manager
            "isGlobalTickThread", "isOwnedByCurrentRegion" -> paperOwner
            "getWorld" -> world
            else -> null
        }
    }
    private val plugin: Plugin = fake(Plugin::class.java) { _, method, _ ->
        when (method) {
            "getServer" -> server

            "getName" -> "Npcs"

            // The coroutine library belongs to the test JVM and must survive closing this runtime.
            "isEnabled" -> true

            else -> null
        }
    }
    private val adapter = fake(MannequinAdapter::class.java) { _, method, _ -> if (method == "spawn") mannequin() else null }
    private val closedDrawings = object : NpcDrawings {
        override val replacesMannequins get() = false

        override fun draw(npc: DrawnNpc): NpcDrawing = error("the drawings have closed")

        override fun nameMannequin(npc: DrawnNpc, entity: LivingEntity): NpcDrawing = naming?.invoke() ?: error("the drawings have closed")
    }
    private val ownRuntime = object : SculkRuntime by runtime {
        override val scope get() = this@NpcRemovalTest.scope
    }
    private val npcs = Npcs(ownRuntime, plugin, Text.DEFAULT, closedDrawings) { adapter }

    private val serverField = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
    private val before = serverField.get(null)

    init {
        // Bukkit.setServer asks for build information only a real server provides.
        serverField.set(null, server)
    }

    @AfterEach
    fun close() {
        try {
            try {
                scope.close()
            } finally {
                runtime.close()
            }
        } finally {
            serverField.set(null, before)
        }
        assertSame(before, serverField.get(null))
    }

    @Test
    fun `a spawn the server cancelled takes no ticket and publishes no NPC`() {
        cancelSpawn = true
        val result = executor.run { npcs.spawn(Location(world, 8.0, 64.0, 8.0), npc {}) }
        assertTrue(result is SculkFailure)
        assertTrue(npcs.spawned.isEmpty())
        assertTrue(tickets.isEmpty())
        assertEquals(0, ticketRemovals)
    }

    @Test
    fun `a caller cancelled on the return from the region leaves no NPC in its open scope`() {
        var returned = false
        val baseline = scope.resources.snapshot().resources
        val caller = runtime.scope.launch {
            npcs.spawn(Location(world, 8.0, 64.0, 8.0), npc {}).getOrThrow()
            returned = true
        }
        executor.tickUntil { npcs.spawned.isNotEmpty() }
        assertFalse(returned)
        caller.cancel()
        executor.tickUntil { caller.isCompleted }
        settle()
        assertFalse(returned)
        assertTrue(npcs.spawned.isEmpty())
        assertEquals(baseline, scope.resources.snapshot().resources)
        assertTrue(standing.isEmpty())
        assertEquals(1, ticketRemovals)
    }

    @Test
    fun `a drawing failure cannot stop deregistration or removal`() {
        naming = { brokenDrawing() }
        val baseline = scope.resources.snapshot().resources
        val npc = executor.run { npcs.spawn(Location(world, 8.0, 64.0, 8.0), npc { nameFor { NpcText("Hi") } }) }.getOrThrow()
        npc.close()
        settle()
        assertTrue(npcs.spawned.isEmpty())
        assertEquals(baseline, scope.resources.snapshot().resources)
        assertTrue(standing.isEmpty())
        assertEquals(1, ticketRemovals)
        assertEquals("drawing failed", runtime.logged.errors.single().cause?.message)
    }

    @Test
    fun `a drawing failure during rollback preserves the setup error and releases the chunk`() {
        val owner = ResourceScope.root("expired")
        naming = {
            owner.close()
            brokenDrawing()
        }
        val failure = assertThrows<IllegalStateException> {
            executor.run { npcs.spawn(Location(world, 8.0, 64.0, 8.0), npc { nameFor { NpcText("Hi") } }, owner) }
        }
        settle()
        assertTrue("expired" in failure.message.orEmpty())
        assertTrue(npcs.spawned.isEmpty())
        assertTrue(standing.isEmpty())
        assertEquals(1, ticketRemovals)
    }

    private fun brokenDrawing(): NpcDrawing = fake(NpcDrawing::class.java) { _, method, _ ->
        if (method == "close") error("drawing failed")
        null
    }

    @Test
    fun `a failed removal gets another attempt and gives the ticket back once`() {
        val npc = spawn()
        failRemoval = true
        npc.close()
        settle()
        assertTrue(standing.isEmpty())
        assertEquals(1, ticketRemovals)
    }

    @Test
    fun `disable on the owner removes a mannequin whose removal is still queued`() {
        val npc = spawn()
        val owner = ExecutionContext.Entity(requireNotNull(npc.entity).ref)
        executor.schedule(
            owner,
            1,
            object : SculkExecutor.Work {
                override fun run() {
                    scope.close()
                    runtime.close()
                }
            },
        )
        npc.close()
        assertEquals(1, standing.size)
        executor.tick()
        assertTrue(standing.isEmpty())
        assertEquals(1, ticketRemovals)
    }

    // The floor API has neither a server build descriptor nor mannequins. Supply just those seams,
    // leaving both service factories and the runtime's ticket store intact.
    private fun paper(): PaperRuntime {
        val platform = FakeRuntime.paper()
        val context = PaperPlatformExtension.Context::class.java.constructors.single().newInstance(plugin, platform, runtime.log, false)
        val paper = PaperRuntime::class.java.constructors.single().newInstance(
            plugin,
            platform,
            PaperExecutor(plugin, "Paper", 4),
            runtime.log,
            false,
            emptyList<PaperPlatformExtension>(),
            context,
        ) as PaperRuntime
        AbstractSculkRuntime::class.java.getDeclaredField("resolvedCapabilities").apply { isAccessible = true }
            .set(paper, runtime.capabilities)
        Npcs::class.java.getDeclaredField("adapter\$delegate").apply { isAccessible = true }.set(Npcs(paper), lazyOf(adapter))
        return paper
    }

    @Test
    fun `the NPC and world factories keep each other's tickets in either order and through a batch`() {
        paperOwner = true
        paper().use { paper ->
            val service = Npcs(paper)
            val worlds = Worlds(paper)
            val at = Location(world, 8.0, 64.0, 8.0)
            val key = WorldKeys.of(world)
            fun spawn() = executor.run { service.spawn(at, npc {}).getOrThrow() }
            fun hold() = executor.run { worlds.ticket(key, ChunkArea(0, 0, 0, 0)).getOrThrow() }
            val first = spawn()
            val second = hold()
            first.close()
            assertEquals(setOf<Any>(0 to 0), tickets)
            second.close()
            assertTrue(tickets.isEmpty())

            val third = hold()
            val fourth = spawn()
            third.close()
            assertEquals(setOf<Any>(0 to 0), tickets)
            var wrote = false
            writing = {
                fourth.close()
                assertEquals(setOf<Any>(0 to 0), tickets)
                wrote = true
            }
            val block = fake(BlockData::class.java) { _, _, _ -> null }
            val edits = BlockEdits.fill(BlockBox.of(8, 64, 8), block)
            executor.run { worlds.edit(key, edits).getOrThrow().await().getOrThrow() }
            assertTrue(wrote)
            assertTrue(tickets.isEmpty())
        }
    }

    private fun spawn(): Npc = executor.run { npcs.spawn(Location(world, 8.0, 64.0, 8.0), npc {}) }.getOrThrow()

    private fun settle() {
        while (executor.pendingCount > 0) executor.tick()
    }

    @Test
    fun `a despawn cancelled before it reaches the mannequin still removes it and gives the chunk back`() {
        val npc = spawn()
        val job = runtime.scope.launch { npc.despawn() }
        executor.tickUntil { !npc.isSpawned }
        assertEquals(1, standing.size, "the removal still waits for the mannequin's thread")
        job.cancel()
        settle()
        assertEquals(emptySet<Entity>(), standing)
        assertEquals(emptySet<Any>(), tickets)
        assertEquals(1, ticketRemovals)
    }

    @Test
    fun `a despawn whose mannequin the server removed first gives the chunk back once`() {
        val npc = spawn()
        val job = runtime.scope.launch { npc.despawn() }
        executor.tickUntil { !npc.isSpawned }
        leave(standing.single())
        settle()
        executor.tickUntil { job.isCompleted }
        settle()
        assertEquals(emptySet<Any>(), tickets)
        assertEquals(1, ticketRemovals)
    }

    @Test
    fun `despawning one NPC keeps the chunk loaded for another in it`() {
        val npc = spawn()
        val neighbour = spawn()
        executor.run { npc.despawn() }
        settle()
        assertFalse(npc.isSpawned)
        assertEquals(setOf<Any>(0 to 0), tickets)
        neighbour.close()
        settle()
        assertEquals(emptySet<Any>(), tickets)
    }

    @Test
    fun `an NPC whose setup fails halfway leaves no mannequin, no ticket and no entry`() {
        val at = Location(world, 8.0, 64.0, 8.0)
        assertThrows<IllegalStateException> { executor.run { npcs.spawn(at, npc { nameFor { NpcText("Hi") } }) } }
        refusingTickets = true
        val refused = assertThrows<IllegalStateException> { executor.run { npcs.spawn(at, npc {}) } }
        assertEquals("no ticket now", refused.message)
        refusingTickets = false
        settle()
        assertEquals(emptySet<Entity>(), standing)
        assertEquals(emptyList<Npc>(), npcs.spawned.toList())
        assertEquals(emptySet<Any>(), tickets)

        spawn().close()
        settle()
        assertEquals(emptySet<Any>(), tickets, "the failures left no count behind")
    }

    @Test
    fun `a ticket both retired and refused as the server stops is given up once`() {
        val npc = spawn()
        val neighbour = spawn()
        closingRegions = true
        leave(npc.entity as Entity)
        closingRegions = false
        assertEquals(setOf<Any>(0 to 0), tickets)
        neighbour.close()
        settle()
        assertEquals(emptySet<Any>(), tickets)
    }

    private fun leave(entity: Entity) {
        if (!standing.remove(entity)) return
        executor.remove(entity.ref)
        val event = EntityRemoveFromWorldEvent(entity, world)
        listeners.forEach { listener ->
            listener.javaClass.getDeclaredMethod("onRemove", event.javaClass).apply { isAccessible = true }.invoke(listener, event)
        }
    }

    private fun mannequin(): LivingEntity {
        val id = UUID.randomUUID()
        return fake(LivingEntity::class.java) { self, method, _ ->
            when (method) {
                "getUniqueId" -> id

                "getType" -> EntityType.ARMOR_STAND

                "isValid" -> self in standing

                "remove" -> {
                    // The region it stands in owns it too.
                    val owners = listOf(
                        ExecutionContext.Entity((self as Entity).ref),
                        ExecutionContext.Region(WorldKey("minecraft:overworld"), 0, 0),
                    )
                    check(paperOwner || owners.any(executor::owns)) { "this thread does not own the mannequin" }
                    if (failRemoval) {
                        failRemoval = false
                        error("removal failed")
                    }
                    leave(self)
                    null
                }

                else -> null
            }
        }.also { if (!cancelSpawn) standing += it }
    }

    private fun <T> fake(type: Class<T>, answer: (Any, String, Array<Any?>) -> Any?): T {
        val handler = InvocationHandler { self, method, args ->
            when (method.name) {
                "equals" -> self === args[0]

                "hashCode" -> System.identityHashCode(self)

                "toString" -> "fake ${type.simpleName}"

                else -> answer(self, method.name, args ?: emptyArray())
                    ?: false.takeIf { method.returnType == Boolean::class.javaPrimitiveType }
            }
        }
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
    }
}
