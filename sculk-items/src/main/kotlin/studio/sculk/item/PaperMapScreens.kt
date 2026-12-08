@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.MapMeta
import org.bukkit.map.MapCanvas
import org.bukkit.map.MapRenderer
import org.bukkit.map.MapView
import studio.sculk.ResourceScope
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.EventPriority
import studio.sculk.event.listen
import studio.sculk.execution.withGlobal
import studio.sculk.paper.PaperRuntime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** [MapScreens] on Paper, Folia and Canvas. */
internal class PaperMapScreens(private val runtime: PaperRuntime) : MapScreens {
    private val open: MutableSet<PaperMapScreen> = ConcurrentHashMap.newKeySet()

    init {
        runtime.events.listen<PlayerQuitEvent>(priority = EventPriority.MONITOR) { event ->
            open.forEach { it.forget(event.player.uniqueId) }
        }
    }

    override val scope: ResourceScope get() = runtime.scope.resources

    override suspend fun create(world: World, picture: MapPicture, scope: ResourceScope): SculkResult<MapScreen> {
        check(!scope.isClosed) { "Cannot make a map screen in closed scope '${scope.name}'." }
        val screen = withGlobal {
            val view = Bukkit.createMap(world)
            view.renderers.toList().forEach(view::removeRenderer)
            view.isTrackingPosition = false
            view.isUnlimitedTracking = false
            view.isLocked = true
            PaperMapScreen(this@PaperMapScreens, view, picture, scope).also { view.addRenderer(it.renderer) }
        }
        open += screen
        scope.own(screen)
        return SculkResult.success(screen)
    }

    internal fun closed(screen: PaperMapScreen) {
        open.remove(screen)
        // The renderer list is the map's own; it is changed only on the thread that created the map.
        runtime.ownerTasks.onGlobal { screen.view.removeRenderer(screen.renderer) }
    }
}

internal class PaperMapScreen(
    private val owner: PaperMapScreens,
    val view: MapView,
    everyone: MapPicture,
    private val scope: ResourceScope,
) : MapScreen {
    @Volatile private var shared: MapPicture = everyone

    private val closed = AtomicBoolean()

    private val own = ConcurrentHashMap<UUID, MapPicture>()

    // The picture last drawn on each viewer's canvas, which keeps its pixels between renders.
    private val drawn = ConcurrentHashMap<UUID, MapPicture>()

    override val mapId: Int = view.id

    override val isOpen: Boolean get() = !closed.get()

    val renderer: MapRenderer = object : MapRenderer(true) {
        // Runs on the thread that ticks the map's holder, every few ticks while a player sees the map.
        override fun render(map: MapView, canvas: MapCanvas, player: Player) {
            if (closed.get()) return
            val picture = pictureFor(player.uniqueId)
            if (drawn.put(player.uniqueId, picture) !== picture) canvas.drawImage(0, 0, picture.image())
        }
    }

    override fun item(): ItemStack = ItemStack(Material.FILLED_MAP).apply { editMeta(MapMeta::class.java) { it.mapView = view } }

    override fun show(picture: MapPicture) {
        shared = picture
    }

    override fun show(viewer: UUID, picture: MapPicture) {
        own[viewer] = picture
    }

    override fun clear(viewer: UUID) {
        own.remove(viewer)
    }

    override fun pictureFor(viewer: UUID): MapPicture = own[viewer] ?: shared

    /** Drops what is kept for a viewer who left; their canvas is gone with them. */
    fun forget(viewer: UUID) {
        own.remove(viewer)
        drawn.remove(viewer)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        own.clear()
        drawn.clear()
        scope.release(this)
        owner.closed(this)
    }

    override fun toString(): String = "MapScreen(map $mapId, ${if (closed.get()) "closed" else "open"})"
}
