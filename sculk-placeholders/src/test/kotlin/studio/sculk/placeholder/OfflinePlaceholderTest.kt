package studio.sculk.placeholder

import net.kyori.adventure.identity.Identity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
import java.util.UUID

@OptIn(SculkExperimental::class)
class OfflinePlaceholderTest {
    private val scope = SculkScope.root("plugin", FakeExecutor()) {}
    private val placeholders = PlaceholderRegistry(scope)
    private val steve = Viewer("steve")

    @Test
    fun `a placeholder registered offline answers by id with a context that is not online`() {
        val seen = mutableListOf<Triple<UUID?, String?, Boolean>>()
        val total = placeholders.audience("votes:total", offline = true) {
            seen += Triple(uniqueId, audience.getOrDefault(Identity.NAME, null), isOnline)
            12
        }

        assertTrue(total.answersOffline)
        assertEquals(SculkResult.success(12), total.value(steve.uniqueId, "Steve"))
        assertEquals(SculkResult.success(12), total.value(steve))
        assertEquals(listOf(Triple(steve.uniqueId, "Steve", false), Triple(steve.uniqueId, null, true)), seen)
    }

    @Test
    fun `a placeholder registered without offline refuses a value by id instead of guessing an audience`() {
        val ping = placeholders.audience("votes:ping") { 7 }

        assertFalse(ping.answersOffline)
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, ping.value(steve.uniqueId))
    }

    @Test
    fun `an offline value is kept with the same audience's online one and invalidated by id`() {
        var calls = 0
        val total = placeholders.audience("votes:total", Refresh.UntilInvalidated, offline = true) { ++calls }

        assertEquals(SculkResult.success(1), total.value(steve.uniqueId))
        assertEquals(SculkResult.success(1), total.value(steve))
        total.invalidate(steve.uniqueId)
        assertEquals(SculkResult.success(2), total.value(steve.uniqueId))
    }
}
