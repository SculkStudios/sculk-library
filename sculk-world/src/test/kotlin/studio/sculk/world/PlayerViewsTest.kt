package studio.sculk.world

import kotlinx.coroutines.test.runTest
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import java.lang.reflect.Proxy
import kotlin.time.Duration

@OptIn(SculkExperimental::class)
class PlayerViewsTest {
    private inline fun <reified T : Any> refusing(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            throw UnsupportedOperationException(method.name)
        } as T

    @Test
    fun `a distance outside what Minecraft allows is refused before the player is touched`() = runTest {
        val scope = ResourceScope.root("views")
        val player = refusing<Player>()
        assertTrue(PlayerViews.distances(player, view = 1, simulation = null, scope) is SculkFailure.InvalidInput)
        assertTrue(PlayerViews.distances(player, view = null, simulation = 33, scope) is SculkFailure.InvalidInput)
        scope.close()
        assertThrows<IllegalStateException> { PlayerViews.distances(player, 8, 8, scope) }
    }

    @Test
    fun `weather lasting no time and a negative explosion are refused before the world is touched`() = runTest {
        assertTrue(Weathers.setNow(refusing<World>(), WorldWeather.RAIN, Duration.ZERO) is SculkFailure.InvalidInput)
        assertThrows<IllegalArgumentException> { Explosions.explode(Location(null, 0.0, 0.0, 0.0), -1f) }
        assertThrows<IllegalArgumentException> { Explosions.explode(Location(null, 0.0, 0.0, 0.0), 4f) }
    }
}
