package studio.sculk.effect.packets

import kotlinx.coroutines.CompletableDeferred
import org.bukkit.Location
import org.bukkit.World
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.effect.WaypointSpec
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WorldKey
import studio.sculk.execution.withEntity
import studio.sculk.getOrThrow
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.Packets
import studio.sculk.packet.TrackedWaypoint
import studio.sculk.packet.TrackedWaypoint.Action
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What each client ends up with, and how often a viewer is asked where they are. */
class PacketWaypointEngineTest {
    private val runtime = FakeRuntime(platform = FakeRuntime.folia()).apply { start() }
    private val executor = runtime.executor
    private val packets = FakePackets(runtime)
    private val players = (1..20).map { FakeEntity("Player $it") }
    private val steve = players.first()
    private val overworld = UUID(0, 1)
    private val nether = UUID(0, 2)
    private val places = HashMap<UUID, Place?>()
    private val clients = HashMap<UUID, Any>()
    private var reads = 0
    private var beforeDecision: () -> Unit = {}

    // While set, every read started since has its answer and waits here to give it.
    private var held: CompletableDeferred<Unit>? = null

    // Runs as a packet is about to reach its client, like a plugin's guard of it.
    private var onSend: (TrackedWaypoint) -> Unit = {}

    // What the backend refuses to send, as often as the test leaves it here.
    private var refused: Action? = null

    // Anything but a removal sent by a thread that does not own the viewer, who may be anywhere by then.
    private val astray = mutableListOf<TrackedWaypoint>()
    private val guarded = object : Packets by packets {
        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): SculkResult<Unit> {
            onSend(packet as TrackedWaypoint)
            if (packet.action != Action.UNTRACK && !executor.owns(ExecutionContext.Entity(player(viewer)))) astray += packet
            if (packet.action == refused) {
                refused = null
                return SculkFailure.OperationFailed("send a waypoint", IllegalStateException("not now"))
            }
            return packets.send(viewer, packet, silently)
        }
    }
    private val place: ViewerPlace = { viewer, use ->
        val seen = places[viewer]?.let { Seen(clients.getOrPut(viewer) { Any() }, it) }
        reads++
        held?.await()
        if (seen == null) {
            use(null)
        } else {
            withEntity(player(viewer)) {
                beforeDecision()
                use(seen)
            }
        }
    }
    private val waypoints = PacketWaypointEngine(guarded, runtime.scope, place)

    init {
        players.forEach { player ->
            packets.join(player, WorldKey("minecraft:overworld"))
            places[player.id] = Place(overworld, 0.0, 64.0, 0.0)
        }
    }

    @AfterEach
    fun close() {
        runtime.close()
        assertEquals(emptyList<TrackedWaypoint>(), astray)
    }

    private fun player(id: UUID) = players.first { it.id == id }

    private fun at(x: Double, world: UUID = overworld): Location {
        val fake = Proxy.newProxyInstance(World::class.java.classLoader, arrayOf(World::class.java)) { _, method, _ ->
            if (method.name == "getUID") world else error("a waypoint asked its world for ${method.name}")
        } as World
        return Location(fake, x, 64.0, 0.0)
    }

    private fun show(range: Double = 50.0, vararg viewers: FakeEntity) =
        waypoints.show(at(1.5), WaypointSpec(range = range), viewers.map { it.id }).getOrThrow()

    private fun sent(viewer: FakeEntity = steve): List<Action> =
        packets.received(viewer.id).filterIsInstance<TrackedWaypoint>().map { it.action }.also { packets.clearReceived(viewer.id) }

    // One interval and the two hops of a check.
    private fun nextCheck() = executor.tick(PositionalWaypoints.CHECK_TICKS + 2)

    /** Which waypoints [viewer]'s client shows after everything it received. */
    private fun onClient(viewer: FakeEntity = steve): Set<UUID> = buildSet {
        packets.received(viewer.id).filterIsInstance<TrackedWaypoint>().forEach {
            if (it.action == Action.TRACK) {
                add(it.id)
            } else if (it.action == Action.UNTRACK) {
                remove(it.id)
            }
        }
    }

    @Test
    fun `a waypoint hidden or closed while it is being sent ends up gone, from the same thread or another`() {
        val endings = listOf<(PositionalWaypoint) -> Unit>({ it.hide(steve.id) }, { it.close() })
        val threads = listOf<(() -> Unit) -> Unit>({ it() }, { CompletableFuture.runAsync(it).get(5, TimeUnit.SECONDS) })
        val other = show(50.0, steve)
        for (end in endings) {
            for (thread in threads) {
                val camp = show(50.0, steve)
                onSend = { packet ->
                    if (packet.id == camp.id && packet.action == Action.TRACK) thread { end(camp) }
                }
                nextCheck()
                assertEquals(setOf(other.id), onClient())
            }
        }
        onSend = {}
        other.move(at(9.5))
        nextCheck()
        assertEquals(Action.UPDATE, sent().last(), "the other waypoint is still checked")
    }

    @Test
    fun `a removal under way on another thread never carries another waypoint into the viewer's next stay`() {
        val hidden = show(50.0, steve)
        val far = waypoints.show(at(1000.5), WaypointSpec(range = 10.0), listOf(steve.id)).getOrThrow()
        nextCheck()
        assertEquals(setOf(hidden.id), onClient())
        val sending = CountDownLatch(1)
        val resumes = CountDownLatch(1)
        onSend = { packet ->
            if (packet.id == hidden.id && packet.action == Action.UNTRACK) {
                sending.countDown()
                check(resumes.await(5, TimeUnit.SECONDS))
            }
        }
        val hiding = CompletableFuture.runAsync { hidden.hide(steve.id) }
        assertTrue(sending.await(5, TimeUnit.SECONDS))
        places[steve.id] = Place(overworld, 1000.0, 64.0, 0.0)
        nextCheck()
        // They leave from beside the waypoint and rejoin far from it, in another world.
        clients[steve.id] = Any()
        places[steve.id] = Place(nether, 0.0, 64.0, 0.0)
        packets.clearReceived(steve.id)
        resumes.countDown()
        hiding.get(5, TimeUnit.SECONDS)
        nextCheck()
        assertEquals(listOf(Action.UNTRACK), sent(), "nothing but the removal was sent")
        places[steve.id] = Place(overworld, 1000.0, 64.0, 0.0)
        nextCheck()
        assertEquals(setOf(far.id), onClient())
    }

    @Test
    fun `a packet the backend fails to send is sent by the next check`() {
        refused = Action.TRACK
        val camp = show(50.0, steve)
        executor.tick(3)
        assertEquals(null to emptyList<Action>(), refused to sent())
        nextCheck()
        assertEquals(listOf(Action.TRACK), sent())

        refused = Action.UPDATE
        camp.move(at(9.5))
        executor.tick(3)
        assertEquals(null to emptyList<Action>(), refused to sent())
        nextCheck()
        assertEquals(9, packets.received(steve.id).filterIsInstance<TrackedWaypoint>().single().position?.x)

        sent()
        refused = Action.UNTRACK
        camp.close()
        assertEquals(null to emptyList<Action>(), refused to sent())
        nextCheck()
        assertEquals(listOf(Action.UNTRACK), sent())
        nextCheck()
        reads = 0
        nextCheck()
        assertEquals(0, reads, "nobody is read for a waypoint that is gone")
    }

    @Test
    fun `a viewer who gets a new level while they are sent a waypoint is sent it again`() {
        show(50.0, steve)
        onSend = {
            onSend = {}
            waypoints.newLevel(steve.id)
        }
        nextCheck()
        assertEquals(listOf(Action.TRACK, Action.TRACK), sent())
        nextCheck()
        assertEquals(emptyList<Action>(), sent())
    }

    @Test
    fun `an answer from before a viewer joined never hides what they were sent since`() {
        places[steve.id] = null
        held = CompletableDeferred()
        val camp = show(50.0, steve)
        executor.tick(3)
        places[steve.id] = Place(overworld, 0.0, 64.0, 0.0)
        val before = held
        held = null
        camp.move(at(2.5))
        nextCheck()
        before?.complete(Unit)
        // Short of the next interval, which would bring it back.
        executor.tick(4)
        assertEquals(setOf(camp.id), onClient())
        camp.hide(steve.id)
        assertEquals(emptySet<UUID>(), onClient())
    }

    @Test
    fun `waypoints added while a viewer is being asked cost them one more question, not one each`() {
        val gate = CompletableDeferred<Unit>()
        held = gate
        val camps = (1..100).map { show(50.0, steve) }
        executor.tick(3)
        assertEquals(1, reads)
        camps.first().move(at(3.5))
        executor.tick(3)
        assertEquals(1, reads)
        held = null
        gate.complete(Unit)
        // Short of the next interval, which reads once more.
        executor.tick(4)
        assertEquals(2, reads)
        assertEquals(camps.map { it.id }.toSet(), onClient())
    }

    @Test
    fun `a viewer who rejoins or gets a new level between two checks is sent the waypoint once more`() {
        val camp = show(50.0, steve)
        nextCheck()
        assertEquals(listOf(Action.TRACK), sent())
        clients[steve.id] = Any()
        nextCheck()
        assertEquals(listOf(Action.TRACK), sent())
        repeat(2) { waypoints.newLevel(steve.id) }
        nextCheck()
        assertEquals(listOf(Action.TRACK), sent())
        nextCheck()
        assertEquals(emptyList<Action>(), sent())
        places[steve.id] = Place(nether, 0.0, 64.0, 0.0)
        waypoints.newLevel(steve.id)
        nextCheck()
        assertEquals(listOf(Action.UNTRACK), sent(), "in the other world a client that kept it loses it")
        assertTrue(camp.isOpen)
    }

    @Test
    fun `a waypoint whose scope closes while it is being shown is refused and leaves nothing open`() {
        val session = runtime.scope.child("session")
        val sessionWaypoints = PacketWaypointEngine(packets, session, place)
        val viewers = object : AbstractList<UUID>() {
            override val size get() = 1

            override fun get(index: Int): UUID {
                session.close()
                return steve.id
            }
        }
        assertThrows<IllegalStateException> { sessionWaypoints.show(at(1.5), WaypointSpec(range = 50.0), viewers) }
        assertEquals(emptyList<PositionalWaypoint>(), sessionWaypoints.shown.toList())
        nextCheck()
        assertEquals(emptyList<Action>(), sent())
    }

    @Test
    fun `a waypoint taken away while a check is under way is never sent again`() {
        val hidden = show(50.0, steve)
        beforeDecision = { hidden.hide(steve.id) }
        nextCheck()
        assertEquals(emptyList<Action>(), sent())
        val closed = show(50.0, steve)
        beforeDecision = closed::close
        nextCheck()
        assertEquals(emptyList<Action>(), sent())
        assertTrue(waypoints.shown.toList() == listOf(hidden) && hidden.viewers.isEmpty())
    }

    @Test
    fun `hiding and closing take back what the client has`() {
        val camp = show(50.0, steve, players[1])
        nextCheck()
        assertEquals(listOf(Action.TRACK), sent())
        camp.hide(steve.id)
        camp.close()
        nextCheck()
        assertEquals(listOf(Action.UNTRACK), sent())
        assertEquals(listOf(Action.TRACK, Action.UNTRACK), sent(players[1]))
    }

    @Test
    fun `a move updates clients still in range and takes the waypoint from the others`() {
        val camp = show(50.0, steve)
        nextCheck()
        sent()
        camp.move(at(20.5))
        nextCheck()
        val update = packets.received(steve.id).filterIsInstance<TrackedWaypoint>().single()
        assertEquals(Action.UPDATE to 20, update.action to update.position?.x)
        sent()
        camp.move(at(1.5, nether))
        nextCheck()
        assertEquals(listOf(Action.UNTRACK), sent())
        camp.move(at(1.5))
        nextCheck()
        assertEquals(listOf(Action.TRACK), sent())
    }

    @Test
    fun `a viewer is asked where they are once per check however many waypoints they have`() {
        val camps = (1..10).map { show(50.0, *players.toTypedArray()) }
        nextCheck()
        reads = 0
        repeat(10) { executor.tick(PositionalWaypoints.CHECK_TICKS) }
        // A check takes a few ticks of its own, so fewer than ten fit.
        val perViewer = reads / players.size
        assertEquals(0, reads % players.size, "every viewer is read as often as the others")
        assertTrue(perViewer in 5..10, "20 viewers of 10 waypoints were each read $perViewer times in 10 intervals")
        camps.forEach { it.close() }
        nextCheck()
        reads = 0
        nextCheck()
        assertEquals(0, reads, "nobody is read for waypoints that are gone")
    }

    @Test
    fun `a viewer who leaves and comes back is sent the waypoint again`() {
        show(50.0, steve)
        nextCheck()
        places[steve.id] = null
        nextCheck()
        assertEquals(listOf(Action.TRACK), sent())
        places[steve.id] = Place(overworld, 0.0, 64.0, 0.0)
        nextCheck()
        assertEquals(listOf(Action.TRACK), sent())
    }
}
