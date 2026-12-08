package studio.sculk.item.testing

import org.bukkit.World
import org.bukkit.inventory.ItemStack
import studio.sculk.ResourceScope
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.MapPicture
import studio.sculk.item.MapScreen
import studio.sculk.item.MapScreens
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * [MapScreens] for tests without a server: it records every screen and which picture each viewer
 * sees. It has no map data, so [FakeMapScreen.item] throws, and it never reads the world it is given.
 * Thread-safe.
 */
@SculkExperimental
public class FakeMapScreens(override val scope: ResourceScope = ResourceScope.root("fake-map-screens")) : MapScreens {
    private val ids = AtomicInteger()
    private val all = CopyOnWriteArrayList<FakeMapScreen>()

    /** Every screen made here, closed or not, in order. */
    public val screens: List<FakeMapScreen> get() = all.toList()

    /** Records a screen with the next map id, owned by [scope]. Throws [IllegalStateException] for a closed scope. */
    override suspend fun draw(world: World, picture: MapPicture, scope: ResourceScope): SculkResult<MapScreen> {
        check(!scope.isClosed) { "Cannot make a map screen in closed scope '${scope.name}'." }
        val screen = FakeMapScreen(ids.getAndIncrement(), picture, scope)
        all += screen
        scope.own(screen)
        return SculkResult.success(screen)
    }

    /** Forgets [viewer]'s own pictures on every screen, as their leaving the server does. */
    public fun leave(viewer: UUID) {
        all.forEach { it.clear(viewer) }
    }
}

/** A screen [FakeMapScreens.draw] made: it keeps the pictures shown, to everyone and per viewer, and refuses [item]. */
@SculkExperimental
public class FakeMapScreen internal constructor(override val mapId: Int, everyone: MapPicture, private val scope: ResourceScope) :
    MapScreen {
    @Volatile private var shared: MapPicture = everyone
    private val own = ConcurrentHashMap<UUID, MapPicture>()
    private val closed = AtomicBoolean()

    override val isOpen: Boolean get() = !closed.get()

    /** Refused: a map item needs the server's map data. Test items on a server. */
    override fun item(): ItemStack =
        throw UnsupportedOperationException("FakeMapScreens has no map data, so there is no map item; test it on a server.")

    override fun show(picture: MapPicture) {
        shared = picture
    }

    override fun show(viewer: UUID, picture: MapPicture) {
        if (isOpen) own[viewer] = picture
    }

    override fun clear(viewer: UUID) {
        own.remove(viewer)
    }

    override fun pictureFor(viewer: UUID): MapPicture = own[viewer] ?: shared

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        own.clear()
        scope.release(this)
    }

    override fun toString(): String = "FakeMapScreen(map $mapId, ${if (isOpen) "open" else "closed"})"
}
