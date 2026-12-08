package studio.sculk.item

import kotlinx.coroutines.test.runTest
import org.bukkit.World
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.item.testing.FakeMapScreens
import java.awt.image.BufferedImage
import java.lang.reflect.Proxy
import java.util.UUID

@OptIn(SculkExperimental::class)
class MapPictureTest {
    private val red = 0xFFFF0000.toInt()
    private val blue = 0xFF0000FF.toInt()

    // Left half red, right half blue.
    private fun halves(width: Int, height: Int) = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply {
        for (x in 0 until width) for (y in 0 until height) setRGB(x, y, if (x < width / 2) red else blue)
    }

    @Test
    fun `a picture is scaled to fill one map`() {
        val picture = MapPicture.of(halves(32, 16))
        assertEquals(red, picture.argb(0, 0))
        assertEquals(blue, picture.argb(127, 127))
        assertThrows<IndexOutOfBoundsException> { picture.argb(128, 0) }
    }

    @Test
    fun `a wall splits the image row by row from the top left`() {
        val tiles = MapPicture.tiles(halves(512, 256), columns = 2, rows = 1)
        assertEquals(2, tiles.size)
        assertEquals(MapPicture.filled(red), tiles[0])
        assertEquals(MapPicture.filled(blue), tiles[1])
        assertThrows<IllegalArgumentException> { MapPicture.tiles(halves(4, 4), 0, 1) }
        assertThrows<IllegalArgumentException> { MapPicture.tiles(halves(4, 4), 33, 1) }
    }

    @Test
    fun `a viewer sees their own picture until it is cleared, and everyone else the shared one`() = runTest {
        val scope = ResourceScope.root("maps")
        val screens = FakeMapScreens()
        val world = Proxy.newProxyInstance(World::class.java.classLoader, arrayOf(World::class.java)) { _, _, _ -> null } as World
        val screen = screens.create(world, MapPicture.filled(red), scope).getOrThrow()
        val alex = UUID.randomUUID()
        val sam = UUID.randomUUID()
        screen.show(alex, MapPicture.filled(blue))
        assertEquals(MapPicture.filled(blue), screen.pictureFor(alex))
        assertEquals(MapPicture.filled(red), screen.pictureFor(sam))
        screens.leave(alex)
        assertEquals(MapPicture.filled(red), screen.pictureFor(alex))
        assertNotEquals(screens.create(world, MapPicture.filled(red), scope).getOrThrow().mapId, screen.mapId)
        scope.close()
        assertFalse(screen.isOpen)
        assertThrows<UnsupportedOperationException> { screen.item() }
    }
}
