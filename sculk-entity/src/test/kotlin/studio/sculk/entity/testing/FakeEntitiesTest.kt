package studio.sculk.entity.testing

import kotlinx.coroutines.test.runTest
import org.bukkit.Location
import org.bukkit.entity.Zombie
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.entity.EntityRemoval
import studio.sculk.entity.EntityState
import studio.sculk.entity.entity
import studio.sculk.getOrThrow

class FakeEntitiesTest {
    private val at = Location(null, 1.0, 64.0, 2.0)
    private val guard = entity<Zombie>()
    private val keeper = entity<Zombie> { persistent = true }

    @Test
    fun `a spawn is recorded with its spec and where it stood, and is tracked until it ends`() = runTest {
        val entities = FakeEntities()
        val handle = entities.spawn(guard, at).getOrThrow()
        val recorded = entities.spawned.single()
        assertSame(handle, recorded)
        assertSame(guard, recorded.spec)
        assertEquals(at, recorded.location)
        assertEquals(EntityState.LOADED, handle.state)
        assertSame(handle, entities.handle(handle.id))
        handle.close()
        assertNull(entities.handle(handle.id))
        assertTrue(entities.tracked.isEmpty())
    }

    @Test
    fun `closing the scope removes what is not persistent and lets go of what is`() = runTest {
        val scope = ResourceScope.root("test")
        val entities = FakeEntities()
        val temporary = entities.spawn(guard, at, scope).getOrThrow()
        val saved = entities.spawn(keeper, at, scope).getOrThrow()
        scope.close()
        assertEquals(EntityState.REMOVED, temporary.state)
        assertEquals(EntityRemoval.Reason.CLOSED, temporary.awaitEnd()?.reason)
        assertEquals(EntityState.RELEASED, saved.state)
        assertNull(saved.awaitEnd())
    }

    @Test
    fun `a persistent entity unloads and loads, a temporary one is gone when its chunk unloads`() = runTest {
        val entities = FakeEntities()
        val saved = entities.spawned(keeper)
        saved.unload()
        assertEquals(EntityState.UNLOADED, saved.state)
        assertFalse(saved.remove(), "an unloaded entity cannot be removed")
        saved.load()
        assertEquals(EntityState.LOADED, saved.state)
        val temporary = entities.spawned(guard)
        temporary.unload()
        assertEquals(EntityRemoval.Reason.UNLOADED, temporary.removal?.reason)
    }

    @Test
    fun `a removal by the server is reported once and the handle ignores everything afterwards`() = runTest {
        val entities = FakeEntities()
        val handle = entities.spawned(guard)
        handle.removeBy(EntityRemoval(EntityRemoval.Reason.DIED, "DEATH"))
        handle.close()
        handle.load()
        assertEquals(EntityRemoval(EntityRemoval.Reason.DIED, "DEATH"), handle.awaitEnd())
        assertEquals(EntityState.REMOVED, handle.state)
    }

    @Test
    fun `remove ends even a persistent entity`() = runTest {
        val handle = FakeEntities().spawned(keeper)
        assertTrue(handle.remove())
        assertFalse(handle.remove())
        assertEquals(EntityRemoval.Reason.CLOSED, handle.removal?.reason)
    }

    @Test
    fun `it refuses what it cannot model and spawns nothing into a closed scope`() = runTest {
        val entities = FakeEntities()
        val handle = entities.spawned(guard)
        assertThrows<UnsupportedOperationException> { handle.entity }
        val closed = ResourceScope.root("closed").apply { close() }
        assertThrows<IllegalStateException> { entities.spawn(guard, at, closed) }
    }

    private suspend fun FakeEntities.spawned(spec: studio.sculk.entity.EntitySpec<Zombie>): FakeEntityHandle<*> {
        spawn(spec, at).getOrThrow()
        return spawned.last()
    }
}
