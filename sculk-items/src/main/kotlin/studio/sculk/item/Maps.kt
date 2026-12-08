package studio.sculk.item

import org.bukkit.World
import org.bukkit.inventory.ItemStack
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import java.awt.Image
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.util.UUID

/**
 * A map's picture: [SIZE] by [SIZE] pixels, immutable. Building one scales and copies the image, so
 * build pictures once, on any thread (an async one for large sources), and show them as often as
 * needed; showing one allocates nothing until a viewer's map redraws.
 */
@SculkExperimental
public class MapPicture private constructor(private val pixels: IntArray) {
    /** The ARGB colour at [x], [y], from the top left; throws [IndexOutOfBoundsException] outside the picture. */
    public fun argb(x: Int, y: Int): Int {
        if (x !in 0 until SIZE || y !in 0 until SIZE) throw IndexOutOfBoundsException("($x, $y) is outside a $SIZE x $SIZE map")
        return pixels[y * SIZE + x]
    }

    /** A copy as an image, which `MapCanvas.drawImage` takes; transparent pixels show the map's paper. */
    internal fun image(): BufferedImage = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB).also {
        it.setRGB(0, 0, SIZE, SIZE, pixels, 0, SIZE)
    }

    override fun equals(other: Any?): Boolean = other is MapPicture && other.pixels.contentEquals(pixels)

    override fun hashCode(): Int = pixels.contentHashCode()

    override fun toString(): String = "MapPicture(${Integer.toHexString(hashCode())})"

    @SculkExperimental
    public companion object {
        /** The width and height of a map in pixels. */
        public const val SIZE: Int = 128

        /** [image] scaled to fill one map. */
        public fun of(image: Image): MapPicture = tiles(image, 1, 1).single()

        /** A picture of one colour, [argb]. */
        public fun filled(argb: Int): MapPicture = MapPicture(IntArray(SIZE * SIZE) { argb })

        /**
         * [image] scaled to [columns] by [rows] maps, for a wall of item frames: row by row from the top
         * left, so the picture at `row * columns + column` hangs in that frame. Throws
         * [IllegalArgumentException] for fewer than one column or row, or more than 32 of either.
         */
        public fun tiles(image: Image, columns: Int, rows: Int): List<MapPicture> {
            require(columns in 1..MAX_TILES && rows in 1..MAX_TILES) { "a wall is 1 to $MAX_TILES maps each way, was $columns x $rows" }
            val whole = BufferedImage(columns * SIZE, rows * SIZE, BufferedImage.TYPE_INT_ARGB)
            val graphics = whole.createGraphics()
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                graphics.drawImage(image, 0, 0, whole.width, whole.height, null)
            } finally {
                graphics.dispose()
            }
            return (0 until rows).flatMap { row ->
                (0 until columns).map { column ->
                    MapPicture(whole.getRGB(column * SIZE, row * SIZE, SIZE, SIZE, null, 0, SIZE))
                }
            }
        }

        private const val MAX_TILES = 32
    }
}

/**
 * Maps whose picture a plugin draws, for everyone or for each viewer apart: images, shop signs,
 * lobby boards. Reached with `MapScreens(runtime)`; every screen ends with its scope at the latest.
 * Thread-safe.
 */
@SculkExperimental
public interface MapScreens {
    /** Where screens belong unless [create] names another scope: the runtime's own. */
    public val scope: ResourceScope

    /**
     * Makes a new map in [world] that shows [picture] to everyone, instead of terrain, until the screen
     * or [scope] closes. Call from a coroutine in a Sculk scope, on any thread: the map is created on
     * the global thread, which owns the server's map data. Each call uses up a map id, which the world
     * keeps; after a restart a map shows its last picture or nothing, so make screens again on enable
     * and hand players the new items.
     *
     * Throws [IllegalStateException] for a closed [scope].
     */
    public suspend fun create(world: World, picture: MapPicture, scope: ResourceScope = this.scope): SculkResult<MapScreen>
}

/**
 * One map a plugin draws. A viewer's map redraws only after its picture changed, once per viewer, on
 * the thread that ticks the map's holder; pictures are shared, never copied per viewer. Every member
 * is thread-safe. Closing stops drawing and forgets every picture; the item stays a blank map.
 */
@SculkExperimental
public interface MapScreen : SculkHandle {
    /** The map's id, which every item of this map carries. */
    public val mapId: Int

    /** A filled map item that shows this screen, new on each call. Any thread. */
    public fun item(): ItemStack

    /** Shows [picture] to every viewer without a picture of their own. */
    public fun show(picture: MapPicture)

    /** Shows [picture] to [viewer] alone, until [clear] or they leave the server. */
    public fun show(viewer: UUID, picture: MapPicture)

    /** Shows [viewer] the picture everyone sees again. */
    public fun clear(viewer: UUID)

    /** The picture [viewer] sees now. */
    public fun pictureFor(viewer: UUID): MapPicture

    /** True until the screen closes. */
    public val isOpen: Boolean
}

/** The [MapScreens] of [runtime]'s plugin: the same instance on every call. */
@SculkExperimental
public fun MapScreens(runtime: PaperRuntime): MapScreens = runtime.service(MapScreens::class) { PaperMapScreens(runtime) }
