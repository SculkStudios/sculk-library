package studio.sculk.entity.testing

import com.destroystokyo.paper.entity.ai.GoalType
import kotlinx.coroutines.test.runTest
import org.bukkit.NamespacedKey
import org.bukkit.entity.Zombie
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.entity.mobGoal
import studio.sculk.getOrThrow
import java.lang.reflect.Proxy
import java.util.UUID

@OptIn(SculkExperimental::class)
class FakeGoalsTest {
    private val id = UUID.randomUUID()
    private val zombie = Proxy.newProxyInstance(Zombie::class.java.classLoader, arrayOf(Zombie::class.java)) { _, method, _ ->
        if (method.name == "getUniqueId") id else throw UnsupportedOperationException(method.name)
    } as Zombie
    private val guard = mobGoal<Zombie>(NamespacedKey("shop", "guard"), GoalType.MOVE) { activateWhen { false } }

    @Test
    fun `a goal ends with its scope and a second goal under the same key replaces the first`() = runTest {
        val scope = ResourceScope.root("goals")
        val entities = FakeEntities()
        val first = entities.goal(zombie, 2, guard, scope).getOrThrow()
        val second = entities.goal(zombie, 3, guard, scope).getOrThrow()
        assertFalse(first.isActive)
        assertEquals(listOf(id, id), entities.goals.map { it.entity })
        assertEquals(3, second.priority)
        scope.close()
        assertFalse(second.isActive)
    }

    @Test
    fun `a negative priority and a closed scope are refused`() = runTest {
        val entities = FakeEntities()
        assertThrows<IllegalArgumentException> { entities.goal(zombie, -1, guard) }
        val closed = ResourceScope.root("closed").also { it.close() }
        assertThrows<IllegalStateException> { entities.goal(zombie, 1, guard, closed) }
        val kept = entities.goal(zombie, 1, guard).getOrThrow()
        entities.goals.single().entityLeft()
        assertTrue(!kept.isActive)
    }
}
