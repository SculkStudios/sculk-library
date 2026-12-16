package studio.sculk.scene

import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.config.ConfigFile
import studio.sculk.config.SculkConfig
import studio.sculk.execution.SculkScope
import studio.sculk.execution.withAsync
import studio.sculk.getOrThrow
import studio.sculk.scene.testing.FakeScene
import studio.sculk.scene.testing.FakeScenes
import studio.sculk.testkit.FakeExecutor
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.UUID

/** Scenes placed in game survive in the file, follow their commands and redraw only where a chunk is loaded. */
class PlacedScenesTest {
    @TempDir
    lateinit var folder: Path

    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw AssertionError("a coroutine failed", it) }
    private val scenes = FakeScenes()
    private val world = world("spawn")
    private val alex = Fixtures.player("Alex")
    private val standing = HashMap<Player, Location>()
    private val problems = ArrayList<Pair<String, SculkFailure>>()
    private val boards = mutableMapOf("alltime" to "Top voters", "daily" to "Top voters today")

    private fun file(): ConfigFile<PlacedScenesFile> =
        SculkConfig.load(folder.resolve("holograms.yml"), PlacedScenesFile.serializer()).getOrThrow()

    private fun placed(file: ConfigFile<PlacedScenesFile>, worlds: Map<String, World> = mapOf("spawn" to world)) = FilePlacedScenes(
        scenes,
        FilePlacedScenes.Store(
            { file.value.placed },
            { list -> withAsync { file.save(file.value.copy(placed = list)) } },
        ),
        scope,
        { place, failure -> problems += place.name to failure },
        { place -> boards[place.name]?.let { title -> scene { text("title", title) } } },
        worldOf = { worlds[it] },
        whereIs = { standing[it] },
    )

    private fun <T> run(block: suspend () -> T): T = executor.run { block() }

    @Test
    fun `a scene created where a player stands is saved with their spot and shown there`() {
        val file = file()
        val holograms = placed(file)
        standing[alex] = Location(world, 10.5, 64.0, -3.0, 90f, 45f)
        assertEquals(PlaceChange.DONE, run { holograms.create("alltime", alex) }.getOrThrow())
        assertEquals(listOf(ScenePlace("alltime", "spawn", 10.5, 64.0, -3.0, 90f, 0f)), file.reload().getOrThrow().placed)
        val scene = holograms.shown.getValue("alltime") as FakeScene
        assertEquals(scene { text("title", "Top voters") }, scene.spec)
    }

    @Test
    fun `creating a name already placed or one the plugin does not show changes nothing`() {
        val holograms = placed(file())
        standing[alex] = Location(world, 0.0, 64.0, 0.0)
        run { holograms.create("alltime", alex) }
        assertEquals(PlaceChange.EXISTS, run { holograms.create("ALLTIME", alex) }.getOrThrow())
        assertTrue(run { holograms.create("weekly", alex) } is SculkFailure)
        assertEquals(listOf("alltime"), holograms.places.map { it.name })
        assertEquals(1, scenes.spawned.size)
    }

    @Test
    fun `moving a scene shows it at the new spot and closes the old one`() {
        val file = file()
        val holograms = placed(file)
        standing[alex] = Location(world, 0.0, 64.0, 0.0)
        run { holograms.create("daily", alex) }
        val before = holograms.shown.getValue("daily")
        standing[alex] = Location(world, 30.0, 70.0, 5.0)
        assertEquals(PlaceChange.DONE, run { holograms.move("daily", alex) }.getOrThrow())
        assertFalse(before.isOpen)
        assertEquals(30.0, file.reload().getOrThrow().placed.single().x)
        assertEquals(PlaceChange.MISSING, run { holograms.move("weekly", alex) }.getOrThrow())
    }

    @Test
    fun `deleting by player removes the nearest scene within reach and nothing further away`() {
        val holograms = placed(file())
        standing[alex] = Location(world, 0.0, 64.0, 0.0)
        run { holograms.create("alltime", alex) }
        standing[alex] = Location(world, 20.0, 64.0, 0.0)
        run { holograms.create("daily", alex) }
        val daily = holograms.shown.getValue("daily")
        standing[alex] = Location(world, 17.0, 64.0, 0.0)
        assertEquals("daily", run { holograms.delete(alex) }.getOrThrow()?.name)
        assertFalse(daily.isOpen)
        assertNull(run { holograms.delete(alex) }.getOrThrow())
        assertEquals(listOf("alltime"), holograms.places.map { it.name })
    }

    @Test
    fun `showing the file again skips a place whose world is not loaded and reports why`() {
        val file = file()
        file.save(PlacedScenesFile(listOf(ScenePlace("alltime", "spawn"), ScenePlace("daily", "event_world"))))
        val holograms = placed(file)
        run { holograms.showAll() }
        assertEquals(setOf("alltime"), holograms.shown.keys)
        val (name, failure) = problems.single()
        assertEquals("daily", name)
        assertTrue(failure.hint.orEmpty().contains("loaded"))
    }

    @Test
    fun `a place appears once when its world loads after the scenes were shown`() {
        val file = file()
        val event = ScenePlace("daily", "event_world")
        file.save(PlacedScenesFile(listOf(ScenePlace("alltime", "spawn"), event, event.copy(name = "DAILY"))))
        val worlds = mutableMapOf("spawn" to world)
        val holograms = placed(file, worlds)
        worlds["event_world"] = world("event_world")
        holograms.loaded("event_world")
        assertEquals(emptyMap<String, Scene>(), holograms.shown, "nothing shows before the plugin asks for it")

        worlds.remove("event_world")
        run { holograms.showAll() }
        val late = world("event_world").also { worlds["event_world"] = it }
        repeat(2) { holograms.loaded("event_world") }
        assertEquals(setOf("alltime", "daily"), holograms.shown.keys)
        assertEquals(2, scenes.spawned.size, "each place once, however often its world is reported")
        assertSame(late, standsIn(holograms.shown.getValue("daily")))
    }

    @Test
    fun `a world that unloads takes its scenes down, and loading it again shows them in the new world`() {
        val file = file()
        file.save(PlacedScenesFile(listOf(ScenePlace("alltime", "spawn"), ScenePlace("daily", "event_world"))))
        val worlds = mutableMapOf("spawn" to world, "event_world" to world("event_world"))
        val holograms = placed(file, worlds)
        run { holograms.showAll() }
        val before = holograms.shown.getValue("daily")
        holograms.unloading("event_world")
        assertFalse(before.isOpen)
        assertEquals(setOf("alltime"), holograms.shown.keys)

        val again = world("event_world").also { worlds["event_world"] = it }
        holograms.loaded("event_world")
        assertSame(again, standsIn(holograms.shown.getValue("daily")))
        assertEquals(3, scenes.spawned.size)
        assertEquals(2, scenes.open.size)

        holograms.close()
        holograms.unloading("event_world")
        holograms.loaded("event_world")
        assertTrue(scenes.open.isEmpty())
    }

    private fun standsIn(scene: Scene): World? = (scene.anchor as Anchor.At).location.world

    @Test
    fun `refreshing redraws only the scenes whose chunk is loaded and updates a spec that changed`() {
        val file = file()
        file.save(PlacedScenesFile(listOf(ScenePlace("alltime", "spawn"), ScenePlace("daily", "spawn"))))
        val holograms = placed(file)
        run { holograms.showAll() }
        val alltime = holograms.shown.getValue("alltime") as FakeScene
        val daily = holograms.shown.getValue("daily") as FakeScene
        alltime.markSpawned(true)
        daily.markSpawned(false)
        boards["alltime"] = "Top voters ever"
        val loop = holograms.refreshEvery(20)
        executor.tick(25)
        assertEquals(1, alltime.refreshes)
        assertEquals(scene { text("title", "Top voters ever") }, alltime.spec)
        assertEquals(0, daily.refreshes)
        loop.close()
        executor.tick(40)
        assertEquals(1, alltime.refreshes)
    }

    @Test
    fun `closing the scope takes every placed scene down and stops refreshing`() {
        val file = file()
        file.save(PlacedScenesFile(listOf(ScenePlace("alltime", "spawn"))))
        val holograms = placed(file)
        run { holograms.showAll() }
        val scene = holograms.shown.getValue("alltime") as FakeScene
        scene.markSpawned(true)
        holograms.refreshEvery(1)
        scope.close()
        executor.tick(5)
        assertFalse(scene.isOpen)
        assertFalse(holograms.isOpen)
        assertEquals(0, scene.refreshes)
    }

    @Test
    fun `a save that fails leaves no scene showing`() {
        val file = file()
        val holograms = FilePlacedScenes(
            scenes,
            FilePlacedScenes.Store({ file.value.placed }, { SculkFailure.InvalidInput("disk", "space", "none") }),
            scope,
            { _, _ -> },
            { scene { text("title", "x") } },
            worldOf = { world },
            whereIs = { standing[it] },
        )
        standing[alex] = Location(world, 0.0, 64.0, 0.0)
        assertTrue(run { holograms.create("alltime", alex) } is SculkFailure)
        assertTrue(holograms.shown.isEmpty())
        assertFalse(scenes.spawned.single().isOpen)
    }

    private fun world(name: String): World {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        return Proxy.newProxyInstance(World::class.java.classLoader, arrayOf(World::class.java)) { self, method, args ->
            when (method.name) {
                "getName" -> name
                "getUID" -> id
                "equals" -> self === args?.get(0)
                "hashCode" -> id.hashCode()
                else -> null
            }
        } as World
    }
}
