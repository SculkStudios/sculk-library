package studio.sculk.region

import kotlinx.coroutines.CoroutineStart
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.event.listen
import studio.sculk.event.observe
import studio.sculk.execution.WorldKey
import studio.sculk.testkit.FakeRuntime
import java.lang.reflect.Proxy
import java.util.UUID

/** Real move events, handed to the listener in the order a server does, with another plugin's handler in between. */
class MoveListenerTest {
    private val runtime = FakeRuntime().apply { start() }
    private val index = RegionIndex()
    private val events = CrossingEvents(
        runtime.scope,
        start = { _, run -> runtime.scope.launch(start = CoroutineStart.UNDISPATCHED) { run() } },
        onFailure = { _, failure -> throw failure },
    )
    private val tracker = CrossingTracker(index, events)
    private val listener = MoveListener(tracker) { WorldKey(it.key.asString()) }
    private val overworld = world("overworld")
    private val daisy = player("Daisy")
    private val asked = mutableListOf<String>()
    private val happened = mutableListOf<String>()

    init {
        index.putAll(
            listOf(
                Region("claim", Cuboid.between(OVERWORLD, 0, 0, 0, 9, 100, 9)),
                Region("vault", Cuboid.between(OVERWORLD, 100, 0, 0, 109, 100, 9)),
            ),
        )
        events.listen<RegionCrossing> { asked += it.describe() }
        events.observe<RegionCrossing> { happened += it.describe() }
        tracker.update(daisy, OVERWORLD, 50.0, 64.0, 5.0, CrossingCause.JOIN)
    }

    @AfterEach
    fun close() = runtime.close()

    private fun RegionCrossing.describe() = "${if (this is RegionEntered) "in" else "out"} ${region.name}"

    private fun at(x: Double) = Location(overworld, x, 64.0, 5.0)

    private fun move(from: Double, to: Double, then: (PlayerMoveEvent) -> Unit = {}): PlayerMoveEvent =
        PlayerMoveEvent(daisy, at(from), at(to)).also { event ->
            listener.onMove(event)
            then(event)
            listener.onMoved(event)
        }

    private fun teleport(from: Double, to: Double, then: (PlayerTeleportEvent) -> Unit = {}): PlayerTeleportEvent =
        PlayerTeleportEvent(daisy, at(from), at(to)).also { event ->
            listener.onTeleport(event)
            then(event)
            listener.onTeleported(event)
        }

    private fun here() = tracker.regions(daisy.uniqueId).names

    @Test
    fun `a move nobody refuses is asked about once and then happens`() {
        assertFalse(move(50.0, 5.0).isCancelled)
        assertEquals(listOf("in claim"), asked)
        assertEquals(listOf("in claim"), happened)
        assertEquals(listOf("claim"), here())
    }

    @Test
    fun `a move another plugin refuses after it was allowed changes nothing and is asked about again`() {
        move(50.0, 5.0) { it.isCancelled = true }
        assertTrue(here().isEmpty())
        assertTrue(happened.isEmpty())
        move(50.0, 5.0)
        assertEquals(listOf("in claim", "in claim"), asked)
        assertEquals(listOf("in claim"), happened)
    }

    @Test
    fun `a teleport another plugin refuses after it was allowed leaves the player in their regions`() {
        move(50.0, 5.0)
        teleport(5.0, 105.0) { it.isCancelled = true }
        assertEquals(listOf("claim"), here())
        assertEquals(listOf("in claim"), happened)
    }

    @Test
    fun `a teleport sent elsewhere after it was allowed is decided for where it goes`() {
        teleport(50.0, 5.0) { it.setTo(at(105.0)) }
        assertEquals(listOf("in claim", "in vault"), asked)
        assertEquals(listOf("in vault"), happened)
        assertEquals(listOf("vault"), here())
    }

    @Test
    fun `a teleport sent into a region that refuses it does not happen`() {
        events.listen<RegionEntered> { if (it.region.name == "vault") it.isCancelled = true }
        assertTrue(teleport(50.0, 5.0) { it.setTo(at(105.0)) }.isCancelled)
        assertTrue(here().isEmpty())
        assertTrue(happened.isEmpty())
    }

    @Test
    fun `a walked move sent elsewhere is settled by the teleport it becomes`() {
        val event = move(50.0, 5.0) { it.setTo(at(105.0)) }
        assertFalse(event.isCancelled)
        assertTrue(here().isEmpty())
        teleport(50.0, 105.0)
        assertEquals(listOf("in vault"), happened)
        assertEquals(listOf("vault"), here())
    }

    @Test
    fun `a teleport cancelled before its decision leaves the outer walk intact`() {
        move(50.0, 5.0) {
            val nested = PlayerTeleportEvent(daisy, at(50.0), at(105.0))
            nested.isCancelled = true
            listener.onTeleported(nested)
        }
        assertEquals(listOf("in claim"), asked)
        assertEquals(asked, happened)
        assertEquals(listOf("claim"), here())
    }

    @Test
    fun `a teleport cancelled after its decision withdraws only its own crossings`() {
        move(50.0, 5.0) { teleport(50.0, 105.0) { it.isCancelled = true } }
        assertEquals(listOf("in claim", "in vault"), asked)
        assertEquals(listOf("in claim"), happened)
        assertEquals(listOf("claim"), here())
    }

    @Test
    fun `a walk reinstated after the decision was skipped is decided before it is observed`() {
        val calls = mutableListOf<String>()
        events.listen<RegionEntered> { calls += "listen" }
        events.observe<RegionEntered> { calls += "observe" }
        listener.onMoved(PlayerMoveEvent(daisy, at(50.0), at(5.0)))
        assertEquals(listOf("listen", "observe"), calls)
        assertEquals(listOf("claim"), here())
    }

    @Test
    fun `a walk cancelled at highest can be reinstated and refused by the entry handler`() {
        events.listen<RegionEntered> { it.isCancelled = true }
        val event = PlayerMoveEvent(daisy, at(50.0), at(5.0))
        event.isCancelled = true
        listener.onMove(event)
        assertTrue(asked.isEmpty())
        event.isCancelled = false
        listener.onMoved(event)
        assertTrue(event.isCancelled)
        assertEquals(listOf("in claim"), asked)
        assertTrue(happened.isEmpty())
        assertTrue(here().isEmpty())
    }

    @Test
    fun `a reinstated walk cannot overwrite a teleport that happened while it was cancelled`() {
        val event = PlayerMoveEvent(daisy, at(50.0), at(5.0))
        event.isCancelled = true
        listener.onMove(event)
        teleport(50.0, 105.0)
        event.isCancelled = false
        listener.onMoved(event)
        assertEquals(listOf("in vault"), asked)
        assertEquals(asked, happened)
        assertEquals(listOf("vault"), here())
    }

    @Test
    fun `a teleport committed inside a walk handler supersedes the walk`() {
        events.listen<RegionEntered> { if (it.cause == CrossingCause.MOVE) teleport(50.0, 105.0) }
        move(50.0, 5.0)
        assertEquals(listOf("in vault"), happened)
        assertEquals(listOf("vault"), here())
    }

    @Test
    fun `an outer teleport keeps its entry decision when a nested teleport adds an exit`() {
        teleport(50.0, 5.0) { teleport(50.0, 105.0) }
        assertEquals(listOf("in claim", "in vault", "out vault"), asked)
        assertEquals(listOf("in vault", "out vault", "in claim"), happened)
        assertEquals(listOf("claim"), here())
    }

    @Test
    fun `a move interrupted by a teleport leaves the player where the teleport took them`() {
        move(50.0, 5.0) { teleport(50.0, 105.0) }
        assertEquals(listOf("vault"), here())
        assertEquals(listOf("in vault"), happened)
    }

    @Test
    fun `an entry added at the destination alone is decided before it is observed even with an empty source`() {
        index.clear()
        val calls = mutableListOf<String>()
        events.listen<RegionCrossing> { calls += "listen ${it.describe()}" }
        events.observe<RegionCrossing> { calls += "observe ${it.describe()}" }
        move(50.0, 5.0) {
            index.put(Region("gate", Cuboid.between(OVERWORLD, 0, 0, 0, 9, 100, 9)))
            tracker.update(daisy, OVERWORLD, 50.0, 64.0, 5.0, CrossingCause.REGIONS_CHANGED)
        }
        assertEquals(listOf("gate"), here())
        assertEquals(listOf("listen in gate", "observe in gate"), calls)
    }

    @Test
    fun `a removed destination is never observed even before the source is reexamined`() {
        move(50.0, 5.0) { index.remove("claim") }
        assertEquals(listOf("in claim"), asked)
        assertTrue(happened.isEmpty())
        assertTrue(here().isEmpty())
    }

    @Test
    fun `an added destination is decided once without repeating the exit or the original entry`() {
        index.put(Region("start", Cuboid.between(OVERWORLD, 45, 0, 0, 55, 100, 9)))
        tracker.update(daisy, OVERWORLD, 50.0, 64.0, 5.0, CrossingCause.REGIONS_CHANGED)
        asked.clear()
        happened.clear()
        move(50.0, 5.0) {
            index.put(Region("gate", Cuboid.between(OVERWORLD, 0, 0, 0, 9, 100, 9)))
            tracker.update(daisy, OVERWORLD, 50.0, 64.0, 5.0, CrossingCause.REGIONS_CHANGED)
        }
        assertEquals(listOf("out start", "in claim", "in gate"), asked)
        assertEquals(asked, happened)
        assertEquals(listOf("claim", "gate"), here())
    }

    @Test
    fun `a replacement destination with different rules gets its own decision`() {
        events.listen<RegionEntered> { if (it.region.priority == 1) it.isCancelled = true }
        val event = move(50.0, 5.0) { index.put(requireNotNull(index.find("claim")).copy(priority = 1)) }
        assertTrue(event.isCancelled)
        assertEquals(listOf("in claim", "in claim"), asked)
        assertTrue(happened.isEmpty())
        assertTrue(here().isEmpty())
    }

    @Test
    fun `a new entry may refuse the whole move at settlement`() {
        events.listen<RegionEntered> { if (it.region.name == "gate") it.isCancelled = true }
        val event = move(50.0, 5.0) { index.put(Region("gate", Cuboid.between(OVERWORLD, 0, 0, 0, 9, 100, 9))) }
        assertTrue(event.isCancelled)
        assertEquals(listOf("in claim", "in gate"), asked)
        assertTrue(happened.isEmpty())
        assertTrue(here().isEmpty())
    }

    @Test
    fun `settling a changed index checks changes made by the new listener too`() {
        events.listen<RegionEntered> { if (it.region.name == "gate") index.remove("claim") }
        move(50.0, 5.0) { index.put(Region("gate", Cuboid.between(OVERWORLD, 0, 0, 0, 9, 100, 9))) }
        assertEquals(listOf("in claim", "in gate"), asked)
        assertEquals(listOf("in gate"), happened)
        assertEquals(listOf("gate"), here())
    }

    @Test
    fun `a region changed while a move is decided does not lose the move`() {
        move(50.0, 5.0) {
            index.put(Region("field", Cuboid.between(OVERWORLD, 0, 0, 0, 60, 100, 9)))
            tracker.update(daisy, OVERWORLD, 50.0, 64.0, 5.0, CrossingCause.REGIONS_CHANGED)
        }
        assertEquals(setOf("claim", "field"), here().toSet())
        assertEquals(listOf("in claim", "in field"), asked)
        assertEquals(listOf("in field", "in claim"), happened)
    }

    @Test
    fun `turning within a block asks nothing`() {
        move(5.1, 5.9)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `crossings among many regions fire in the sets' order, for those that changed only`() {
        val shared = (0 until 50).map { Region("shared-%02d".format(it), Cuboid.between(OVERWORLD, 200, 0, 0, 240, 100, 9)) }
        val left = (0 until 20).map { Region("west-%02d".format(it), Cuboid.between(OVERWORLD, 200, 0, 0, 219, 100, 9)) }
        val right = (0 until 20).map { Region("east-%02d".format(it), Cuboid.between(OVERWORLD, 220, 0, 0, 240, 100, 9)) }
        index.putAll(shared + left + right)
        teleport(50.0, 205.0)
        happened.clear()
        move(219.5, 220.5)
        assertEquals(left.map { "out ${it.name}" } + right.map { "in ${it.name}" }, happened)
        happened.clear()
        move(220.5, 221.5)
        assertTrue(happened.isEmpty())
    }

    private fun world(name: String): World = Proxy.newProxyInstance(World::class.java.classLoader, arrayOf(World::class.java)) {
            self,
            method,
            args,
        ->
        when (method.name) {
            "getKey" -> NamespacedKey("minecraft", name)
            "getUID" -> UUID.nameUUIDFromBytes(name.toByteArray())
            "getName", "toString" -> name
            "hashCode" -> name.hashCode()
            "equals" -> self === args?.firstOrNull()
            else -> throw UnsupportedOperationException("the test world has no ${method.name}")
        }
    } as World
}
