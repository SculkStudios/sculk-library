package studio.sculk.entity.testing

import kotlinx.coroutines.test.runTest
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.ResourceScope
import studio.sculk.entity.Steering
import studio.sculk.getOrThrow
import java.lang.reflect.Proxy
import java.util.UUID

class FakeControlsTest {
    private fun player(id: UUID = UUID.randomUUID()): Player =
        Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getUniqueId" -> id
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Player

    @Test
    fun `controls deliver the keys held at the start and then only changes`() = runTest {
        val entities = FakeEntities()
        val seen = mutableListOf<Steering>()
        val controls = entities.controls(player()) { seen += it }.getOrThrow()
        val fake = entities.controls.single()
        fake.press(Steering(forward = true))
        fake.press(Steering(forward = true))
        fake.press(Steering(forward = true, left = true))
        assertEquals(listOf(Steering.NONE, Steering(forward = true), Steering(forward = true, left = true)), seen)
        assertEquals(Steering(forward = true, left = true), controls.steering)
    }

    @Test
    fun `controls end with their scope and hold nothing afterwards`() = runTest {
        val scope = ResourceScope.root("test")
        val entities = FakeEntities()
        val seen = mutableListOf<Steering>()
        val controls = entities.controls(player(), scope) { seen += it }.getOrThrow()
        entities.controls.single().press(Steering(jump = true))
        scope.close()
        entities.controls.single().press(Steering(sneak = true))
        assertFalse(controls.isActive)
        assertEquals(Steering.NONE, controls.steering)
        assertEquals(2, seen.size)
    }

    @Test
    fun `steering folds opposite keys into one direction`() {
        assertEquals(1, Steering(forward = true).ahead)
        assertEquals(-1, Steering(backward = true).ahead)
        assertEquals(0, Steering(forward = true, backward = true).ahead)
        assertEquals(1, Steering(left = true).sideways)
        assertEquals(-1, Steering(right = true).sideways)
        assertTrue(Steering.NONE.isIdle)
        assertFalse(Steering(sprint = true).isIdle)
    }
}
