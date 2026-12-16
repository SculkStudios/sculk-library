package studio.sculk.scene

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.Comment
import studio.sculk.config.ConfigFile
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.execution.getOrNull
import studio.sculk.execution.withAsync
import studio.sculk.execution.withGlobal
import studio.sculk.failureOrNull
import studio.sculk.paper.withEntity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** One scene an operator placed in game, as a configuration file keeps it; [name] is what commands call it. */
@SculkExperimental
@Serializable
public data class ScenePlace(
    @Comment("The name commands use for it.")
    val name: String = "",
    @Comment("The world it stands in.")
    val world: String = "world",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    @Comment("Which way it faces, for displays that do not turn to the viewer.")
    val yaw: Float = 0f,
    val pitch: Float = 0f,
) {
    @SculkExperimental
    public companion object
}

/** A configuration file that holds only placed scenes, for a plugin without a file of its own to keep them in. */
@SculkExperimental
@Serializable
public data class PlacedScenesFile(
    @Comment("The scenes placed in game. The plugin's commands change this list; an edit by hand counts after a reload.")
    val placed: List<ScenePlace> = emptyList(),
) {
    @SculkExperimental
    public companion object
}

/** What a change to the placed scenes did. */
@SculkExperimental
public enum class PlaceChange {
    /** It was made, saved and shown. */
    DONE,

    /** Nothing changed: a scene of that name is already placed. */
    EXISTS,

    /** Nothing changed: no scene of that name is placed. */
    MISSING,
}

/**
 * Scenes an operator places in game, such as leaderboard holograms, kept in a configuration file so they come back
 * after a restart. Each place shows the spec its plugin gives for it, at its spot, to everyone; a scene stands in the
 * region owning its chunk and appears when that chunk loads, Folia included.
 *
 * The suspending members run in a Sculk coroutine, such as a command executor: they read a player on the player's
 * own thread, look a world up on the global region and write the file off the game threads. Changes are made one at
 * a time; names match whatever their case. Closing it, or the scope it was made in, takes every scene down.
 */
@SculkExperimental
public interface PlacedScenes : SculkHandle {
    /** The places the file holds now. */
    public val places: List<ScenePlace>

    /** The scenes showing now, by place name. */
    public val shown: Map<String, Scene>

    /** False once it closed, by [close] or with its scope. */
    public val isOpen: Boolean

    /**
     * Places a scene called [name] where [player] stands, facing their way, then saves the file and shows it.
     * [PlaceChange.EXISTS] when one of that name is placed. Fails, changing nothing, when [name] is blank or not one
     * the plugin shows, when [player] has left, when the spec is refused or when the file will not save.
     */
    public suspend fun create(name: String, player: Player): SculkResult<PlaceChange>

    /** Moves the scene called [name] to where [player] stands, as [create] places one; [PlaceChange.MISSING] when none is placed. */
    public suspend fun move(name: String, player: Player): SculkResult<PlaceChange>

    /** Takes the scene called [name] down and out of the file; [PlaceChange.MISSING] when none is placed. */
    public suspend fun delete(name: String): SculkResult<PlaceChange>

    /**
     * Deletes the placed scene nearest [player], within [within] blocks in their world, as the other [delete] does,
     * and returns its place; null when none is that close.
     */
    public suspend fun delete(player: Player, within: Double = DEFAULT_REACH): SculkResult<ScenePlace?>

    /**
     * Takes every scene down and shows the places the file holds now, as after the file was reloaded. A place whose
     * name the plugin does not show or whose spec is refused is skipped and reported. One whose world is not loaded
     * is reported too, and appears when that world loads. From then on the scenes follow their worlds: a world that
     * unloads takes its scenes down, and they come back when it loads again.
     */
    public suspend fun showAll()

    /**
     * Asks the spec of every scene whose chunk is loaded again, updates the scene when it changed and renders its
     * text again, for values that change without a placeholder signalling it. A scene whose chunk is not loaded is
     * skipped and costs nothing. Any thread: the entities change on their own region's thread.
     */
    public fun refresh()

    /** Calls [refresh] every [ticks], at least one, until the handle or these placed scenes close. */
    public fun refreshEvery(ticks: Int): SculkHandle

    @SculkExperimental
    public companion object {
        /** How far, in blocks, [delete] by player looks for the nearest scene. */
        public const val DEFAULT_REACH: Double = 5.0
    }
}

/**
 * Placed scenes kept in [file], each showing [spec] for its place, owned by [scope]. [spec] returns null for a name
 * the plugin does not show, and is called from any thread, so it must not touch the world. [onProblem] hears why a
 * place in the file could not be shown, with the remedy in [SculkFailure.hint]; left out, each such place is one warning
 * in the plugin's log per [PlacedScenes.showAll]. Shows nothing until [PlacedScenes.showAll].
 *
 * ```kotlin
 * val holograms = scenes.placed(file, sculk.scope) { place -> boards[place.name]?.let(::hologram) }
 * holograms.showAll()
 * holograms.refreshEvery(30 * 20)
 * ```
 */
@SculkExperimental
public fun Scenes.placed(
    file: ConfigFile<PlacedScenesFile>,
    scope: SculkScope,
    onProblem: (ScenePlace, SculkFailure) -> Unit = LoggedProblems(scope),
    spec: (ScenePlace) -> SceneSpec?,
): PlacedScenes = placed(file, PlacedScenesFile::placed, { current, places -> current.copy(placed = places) }, scope, onProblem, spec)

/**
 * Placed scenes kept in a list inside a plugin's own [file]: [places] reads the list from the file's value and
 * [withPlaces] returns the value with the list replaced, leaving every other key as it was. Otherwise as the other [placed].
 */
@SculkExperimental
public fun <T : Any> Scenes.placed(
    file: ConfigFile<T>,
    places: (T) -> List<ScenePlace>,
    withPlaces: (T, List<ScenePlace>) -> T,
    scope: SculkScope,
    onProblem: (ScenePlace, SculkFailure) -> Unit = LoggedProblems(scope),
    spec: (ScenePlace) -> SceneSpec?,
): PlacedScenes = FilePlacedScenes(
    this,
    FilePlacedScenes.Store({ places(file.value) }, { list -> withAsync { file.save(withPlaces(file.value, list)) } }),
    scope,
    onProblem,
    spec,
    worldOf = { name -> withGlobal { Bukkit.getWorld(name) } },
    whereIs = { player -> withEntity(player) { player.location }.getOrNull() },
    follow = { watcher -> (this as? PaperScenes)?.follow(watcher) ?: SculkHandle.NONE },
)

/**
 * Reports each place's problem through [SculkScope.failures] once until [forget], since a refresh meets the same
 * problem again every time.
 */
internal class LoggedProblems(private val scope: SculkScope) : (ScenePlace, SculkFailure) -> Unit {
    private val reported = ConcurrentHashMap.newKeySet<Pair<ScenePlace, String>>()

    override fun invoke(place: ScenePlace, failure: SculkFailure) {
        if (reported.add(place to failure.message)) scope.failures.report(failure)
    }

    fun forget() = reported.clear()
}

/** Hears of worlds by name, on the thread the server loads or unloads them on. */
internal interface WorldWatcher {
    fun loaded(world: String)

    /** [world] is about to unload and no plugin refused it. */
    fun unloading(world: String)
}

// The world and the player are read through [worldOf] and [whereIs], which unit tests replace.
internal class FilePlacedScenes(
    private val scenes: Scenes,
    private val store: Store,
    private val scope: SculkScope,
    private val onProblem: (ScenePlace, SculkFailure) -> Unit,
    private val spec: (ScenePlace) -> SceneSpec?,
    private val worldOf: suspend (String) -> World?,
    private val whereIs: suspend (Player) -> Location?,
    follow: (WorldWatcher) -> SculkHandle = { SculkHandle.NONE },
) : PlacedScenes,
    WorldWatcher {
    class Store(val read: () -> List<ScenePlace>, val write: suspend (List<ScenePlace>) -> SculkResult<Unit>)

    // A scene belongs to one load of its world, so the world that unloads takes it down for good.
    private class Shown(val world: String, val scene: Scene)

    // First come, first served: what follows a world's load never overtakes what followed the unload before it.
    private val edits = Mutex()
    private val showing = ConcurrentHashMap<String, Shown>()
    private val loops = CopyOnWriteArrayList<SculkHandle>()

    // Written holding [edits]: worlds that load bring their places only once the plugin asked for them all.
    private var shownAll = false
    private val worlds = follow(this)
    private val owner = scope.resources.ownedHandle(::takeDown)

    @Volatile override var isOpen: Boolean = true
        private set

    override val places: List<ScenePlace> get() = store.read()

    override val shown: Map<String, Scene> get() = showing.mapValues { it.value.scene }

    override suspend fun create(name: String, player: Player): SculkResult<PlaceChange> = edits.withLock {
        if (name.isBlank()) return@withLock invalid("scene name", "a name", "a blank one")
        val placed = store.read()
        if (placed.any { it.name.equals(name, ignoreCase = true) }) return@withLock SculkResult.success(PlaceChange.EXISTS)
        val (place, location) = here(name, player) ?: return@withLock gone(player)
        replace(place, location, placed + place)
    }

    override suspend fun move(name: String, player: Player): SculkResult<PlaceChange> = edits.withLock {
        val placed = store.read()
        val old = placed.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return@withLock SculkResult.success(PlaceChange.MISSING)
        val (place, location) = here(old.name, player) ?: return@withLock gone(player)
        replace(place, location, placed.map { if (it === old) place else it })
    }

    override suspend fun delete(name: String): SculkResult<PlaceChange> = edits.withLock { deleteLocked(name) }

    override suspend fun delete(player: Player, within: Double): SculkResult<ScenePlace?> = edits.withLock {
        val at = whereIs(player) ?: return@withLock gone(player)
        val world = at.world?.name
        val nearest = store.read()
            .filter { it.world == world }
            .map { it to distanceSquared(it, at) }
            .filter { (_, distance) -> distance <= within * within }
            .minByOrNull { (_, distance) -> distance }
            ?.first
            ?: return@withLock SculkResult.success(null)
        when (val deleted = deleteLocked(nearest.name)) {
            is SculkResult.Success -> SculkResult.success(nearest)
            is SculkFailure -> deleted
        }
    }

    override suspend fun showAll() {
        edits.withLock {
            shownAll = true
            (onProblem as? LoggedProblems)?.forget()
            showing.values.forEach { it.scene.close() }
            showing.clear()
            val seen = HashSet<String>()
            for (place in store.read()) {
                if (!seen.add(place.name.lowercase())) {
                    onProblem(place, SculkFailure.InvalidInput("placed scene '${place.name}'", "a name no other place has", place.name))
                    continue
                }
                show(place)
            }
        }
    }

    private suspend fun show(place: ScenePlace) {
        val world = worldOf(place.world) ?: return onProblem(place, unloaded(place))
        when (val shown = spawn(place, Anchor.at(at(place, world)))) {
            is SculkResult.Success -> showing[key(place.name)] = Shown(place.world, shown.value)
            is SculkFailure -> onProblem(place, shown)
        }
    }

    override fun loaded(world: String) = inTurn {
        if (!shownAll) return@inTurn
        store.read().distinctBy { key(it.name) }
            .filter { it.world.equals(world, ignoreCase = true) && !showing.containsKey(key(it.name)) }
            .forEach { show(it) }
    }

    override fun unloading(world: String) = inTurn {
        for ((name, shown) in showing) {
            if (shown.world.equals(world, ignoreCase = true)) showing.remove(name)?.scene?.close()
        }
    }

    // Undispatched, so changes queue for the lock in the order the server made theirs.
    private fun inTurn(change: suspend () -> Unit) {
        if (!isOpen || scope.isClosed) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) { edits.withLock { if (isOpen) change() } }
    }

    override fun refresh() {
        val spawned = shown.filterValues { it.isOpen && it.isSpawned }
        if (spawned.isEmpty()) return
        // A name written twice in the file is the first place's, as when they are shown.
        val placed = HashMap<String, ScenePlace>()
        store.read().forEach { placed.putIfAbsent(key(it.name), it) }
        for ((name, scene) in spawned) {
            val place = placed[name] ?: continue
            val next = spec(place) ?: continue
            if (next != scene.spec) scene.update(next).failureOrNull()?.let { onProblem(place, it) }
            scene.refresh()
        }
    }

    override fun refreshEvery(ticks: Int): SculkHandle {
        require(ticks >= 1) { "placed scenes refresh at most once a tick, not every $ticks ticks" }
        check(isOpen) { "these placed scenes are closed" }
        // On the global region, so the wait counts server ticks; refresh hands each change to its scene's region.
        val job = scope.launch {
            withGlobal {
                while (isActive) {
                    delayTicks(ticks)
                    refresh()
                }
            }
        }
        val loop = SculkHandle.once {
            job.cancel()
        }
        loops += loop
        return loop
    }

    override fun close() {
        owner.close()
    }

    private fun takeDown() {
        isOpen = false
        worlds.close()
        loops.forEach { it.close() }
        showing.values.forEach { it.scene.close() }
        showing.clear()
    }

    // Shown before the file is saved, so a refused spec changes nothing on disk; the put closes a moved scene.
    private suspend fun replace(place: ScenePlace, location: Location, list: List<ScenePlace>): SculkResult<PlaceChange> {
        val scene = when (val shown = spawn(place, Anchor.at(location))) {
            is SculkResult.Success -> shown.value
            is SculkFailure -> return shown
        }
        store.write(list).failureOrNull()?.let { failure ->
            scene.close()
            return failure
        }
        showing.put(key(place.name), Shown(place.world, scene))?.scene?.close()
        return SculkResult.success(PlaceChange.DONE)
    }

    private suspend fun deleteLocked(name: String): SculkResult<PlaceChange> {
        val placed = store.read()
        val old = placed.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return SculkResult.success(PlaceChange.MISSING)
        store.write(placed - old).failureOrNull()?.let { return it }
        showing.remove(key(old.name))?.scene?.close()
        return SculkResult.success(PlaceChange.DONE)
    }

    private fun spawn(place: ScenePlace, anchor: Anchor): SculkResult<Scene> {
        check(isOpen) { "these placed scenes are closed" }
        val look = spec(place) ?: return invalid("placed scene '${place.name}'", "a name this plugin shows", place.name)
        return scenes.spawn(look, anchor, Visibility.Everyone, scope)
    }

    private suspend fun here(name: String, player: Player): Pair<ScenePlace, Location>? {
        val at = whereIs(player) ?: return null
        val world = at.world ?: return null
        // Pitch stays level: a player looking down would otherwise tilt every fixed display.
        val place = ScenePlace(name, world.name, at.x, at.y, at.z, at.yaw)
        return place to at(place, world)
    }

    private fun at(place: ScenePlace, world: World): Location = Location(world, place.x, place.y, place.z, place.yaw, place.pitch)

    private fun key(name: String): String = name.lowercase()

    private fun distanceSquared(place: ScenePlace, at: Location): Double {
        val dx = place.x - at.x
        val dy = place.y - at.y
        val dz = place.z - at.z
        return dx * dx + dy * dy + dz * dz
    }

    private fun gone(player: Player): SculkFailure =
        SculkFailure.InvalidInput("scene placement", "a player standing in a world", "${player.name}, who left", "Run it in game.")

    private fun unloaded(place: ScenePlace): SculkFailure = SculkFailure.InvalidInput(
        "placed scene '${place.name}' world",
        "a loaded world",
        place.world,
        "It appears once the world is loaded; to show it before, move it to a loaded world.",
    )

    private fun <T> invalid(location: String, expected: String, received: String): SculkResult<T> =
        SculkFailure.InvalidInput(location, expected, received)
}
