package studio.sculk.entity.testing

import kotlinx.coroutines.test.runTest
import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.attribute.AttributeModifier
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.entity.AttributeKey
import studio.sculk.entity.ScopedModifier
import studio.sculk.entity.SeatEnd
import studio.sculk.getOrThrow
import java.lang.reflect.Proxy
import java.util.UUID

class FakeSeatsAndModifiersTest {
    private val at = Location(null, 1.5, 64.0, 2.5)
    private val speed = ScopedModifier(Key.key("test", "haste"), 0.2, AttributeModifier.Operation.ADD_SCALAR)

    private fun player(id: UUID = UUID.randomUUID()): Player =
        Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getUniqueId" -> id
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Player

    @Test
    fun `a seat ends once, with the first reason, and leaves its scope`() = runTest {
        val scope = ResourceScope.root("test")
        val entities = FakeEntities()
        val seat = entities.sit(player(), at, scope).getOrThrow()
        assertNull(seat.end)
        entities.seats.single().endBy(SeatEnd.DISMOUNTED)
        entities.seats.single().endBy(SeatEnd.QUIT)
        assertEquals(SeatEnd.DISMOUNTED, seat.awaitEnd())
        scope.close()
        assertEquals(SeatEnd.DISMOUNTED, seat.end)
    }

    @Test
    fun `closing the scope stands every seated player up`() = runTest {
        val scope = ResourceScope.root("test")
        val entities = FakeEntities()
        val seat = entities.sit(player(), at, scope).getOrThrow()
        scope.close()
        assertEquals(SeatEnd.CLOSED, seat.awaitEnd())
    }

    @Test
    fun `a player already sitting cannot sit again until the seat ends`() = runTest {
        val entities = FakeEntities()
        val rider = player()
        val first = entities.sit(rider, at).getOrThrow()
        assertTrue(entities.sit(rider, at) is SculkFailure.InvalidInput)
        first.close()
        entities.sit(rider, at).getOrThrow()
    }

    @Test
    fun `a modifier under the same key replaces the earlier one, and the scope removes the rest`() = runTest {
        val scope = ResourceScope.root("test")
        val entities = FakeEntities()
        val target = player()
        val first = entities.modify(target, AttributeKey.MOVEMENT_SPEED, speed, scope).getOrThrow()
        val second = entities.modify(target, AttributeKey.MOVEMENT_SPEED, speed.copy(amount = 0.4), scope).getOrThrow()
        assertFalse(first.isActive)
        assertTrue(second.isActive)
        scope.close()
        assertFalse(second.isActive)
    }

    @Test
    fun `a closed scope takes no seats and no modifiers`() = runTest {
        val scope = ResourceScope.root("test")
        scope.close()
        val entities = FakeEntities()
        assertThrows<IllegalStateException> { entities.sit(player(), at, scope) }
        assertThrows<IllegalStateException> { entities.modify(player(), AttributeKey.ARMOR, speed, scope) }
    }

    @Test
    fun `a scoped modifier must have a finite amount`() {
        assertThrows<IllegalArgumentException> { speed.copy(amount = Double.NaN) }
    }
}
