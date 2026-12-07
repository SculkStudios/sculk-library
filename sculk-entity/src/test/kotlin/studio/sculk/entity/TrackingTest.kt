package studio.sculk.entity

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.bukkit.event.entity.EntityRemoveEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The handle's state machine, which the real handle drives from server events. */
class TrackingTest {
    private val died = EntityRemoval(EntityRemoval.Reason.DIED, "DEATH")

    @Test
    fun `a new tracking holds its entity and is loaded`() {
        val tracking = Tracking("first")
        assertEquals("first", tracking.entity)
        assertEquals(EntityState.LOADED, tracking.state)
        assertNull(tracking.removal)
        assertFalse(tracking.isEnded)
    }

    @Test
    fun `an unload drops the entity and a load brings the new object back`() {
        val tracking = Tracking("first")
        assertTrue(tracking.unloaded())
        assertNull(tracking.entity)
        assertEquals(EntityState.UNLOADED, tracking.state)
        assertTrue(tracking.loaded("second"))
        assertEquals("second", tracking.entity)
        assertEquals(EntityState.LOADED, tracking.state)
    }

    @Test
    fun `it ends exactly once and nothing changes it afterwards`() {
        val tracking = Tracking("first")
        assertTrue(tracking.removed(died))
        assertFalse(tracking.removed(CLOSED_BY_HANDLE))
        assertFalse(tracking.released())
        assertFalse(tracking.loaded("again"))
        assertFalse(tracking.unloaded())
        assertEquals(EntityState.REMOVED, tracking.state)
        assertEquals(died, tracking.removal)
        assertNull(tracking.entity)
    }

    @Test
    fun `a release ends it with no removal`() = runTest {
        val tracking = Tracking("first")
        assertTrue(tracking.released())
        assertEquals(EntityState.RELEASED, tracking.state)
        assertNull(tracking.awaitEnd())
    }

    @Test
    fun `a waiter wakes with the removal that ended it`() = runTest {
        val tracking = Tracking("first")
        val waiter = async { tracking.awaitEnd() }
        yield()
        assertFalse(waiter.isCompleted)
        tracking.removed(died)
        assertEquals(died, waiter.await())
    }

    @Test
    fun `the end hook runs once, before a waiter that resumes inline sees the end`() = runTest {
        val order = mutableListOf<String>()
        val tracking = Tracking("first") { order += "hook" }
        launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            tracking.awaitEnd()
            order += "waiter"
        }
        tracking.removed(died)
        tracking.released()
        assertEquals(listOf("hook", "waiter"), order)
    }

    @Test
    fun `every Bukkit removal cause maps to a reason, and unknown ones to other with their name`() {
        val expected = mapOf(
            "DEATH" to EntityRemoval.Reason.DIED,
            "DESPAWN" to EntityRemoval.Reason.DESPAWNED,
            "UNLOAD" to EntityRemoval.Reason.UNLOADED,
            "TRANSFORMATION" to EntityRemoval.Reason.TRANSFORMED,
            "MERGE" to EntityRemoval.Reason.MERGED,
            "PLUGIN" to EntityRemoval.Reason.REMOVED,
            "DISCARD" to EntityRemoval.Reason.REMOVED,
        )
        EntityRemoveEvent.Cause.entries.forEach { cause ->
            val removal = removalOf(cause.name)
            assertEquals(expected[cause.name] ?: EntityRemoval.Reason.OTHER, removal.reason, cause.name)
            assertEquals(cause.name, removal.detail)
        }
        assertEquals(EntityRemoval(EntityRemoval.Reason.OTHER, "SOMETHING_NEW"), removalOf("SOMETHING_NEW"))
    }
}
