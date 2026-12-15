@file:OptIn(SculkExperimental::class)

package studio.sculk.placeholder

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.getOrNull
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.text.Text
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class AudienceSnapshotTest {
    private class Voter(val total: Int, val streak: Int)

    private val clock = FakeClock()
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw AssertionError("unexpected failure", it) }
    private val placeholders = PlaceholderRegistry(scope, clock)
    private val text = Text.DEFAULT
    private val steve = Viewer("Steve")
    private val stored = mutableMapOf(steve.uniqueId to Voter(12, 3))
    private val loaded = mutableListOf<UUID>()

    private val voter = placeholders.audienceSnapshot("votes:voter", Refresh.Every(30.seconds)) { id ->
        loaded += id
        stored[id]
    }
    private val total = voter.audience("votes:total") { it?.total ?: 0 }
    private val streak = voter.audience("votes:streak") { it?.streak ?: 0 }

    @Test
    fun `many placeholders over one snapshot share one load per player`() {
        val resolver = placeholders.resolver(steve)
        assertEquals("0 0", text.render("<votes_total> <votes_streak>", resolver).plain(), "nothing is loaded yet")
        executor.tick()
        assertEquals("12 3", text.render("<votes_total> <votes_streak>", resolver).plain())
        assertEquals(listOf(steve.uniqueId), loaded)
    }

    @Test
    fun `priming loads before the first render asks`() {
        voter.prime(steve.uniqueId)
        executor.tick()
        assertEquals(12, total.value(steve).getOrNull())
        assertEquals(1, loaded.size)
    }

    @Test
    fun `a loaded value signals a change for every placeholder made from the snapshot`() {
        val changes = mutableListOf<PlaceholderChange>()
        placeholders.onChange { changes += it }
        voter.prime(steve.uniqueId)
        executor.tick()
        assertEquals(
            setOf(PlaceholderChange.Audience(total.key, steve.uniqueId), PlaceholderChange.Audience(streak.key, steve.uniqueId)),
            changes.toSet(),
        )
    }

    @Test
    fun `invalidating a player reloads their snapshot and shows the old value meanwhile`() {
        voter.prime(steve.uniqueId)
        executor.tick()
        stored[steve.uniqueId] = Voter(13, 4)
        voter.invalidate(steve.uniqueId)
        assertEquals(12, total.value(steve).getOrNull(), "the old value stays shown while the new one loads")
        executor.tick()
        assertEquals(13, total.value(steve).getOrNull())
        assertEquals(4, streak.value(steve).getOrNull())
        assertEquals(2, loaded.size)
    }

    @Test
    fun `an offline player is answered from the same snapshot`() {
        val offline = UUID.randomUUID()
        stored[offline] = Voter(7, 1)
        voter.prime(offline)
        executor.tick()
        assertEquals(7, total.value(offline).getOrNull())
        assertTrue(total.answersOffline)
    }

    @Test
    fun `an audience without an id reads no snapshot`() {
        assertEquals(0, total.value(Console()).getOrNull())
        assertEquals(0, executor.pendingCount)
    }

    @Test
    fun `closing the snapshot closes its placeholders, and a closed registry makes no snapshot`() {
        voter.close()
        assertTrue(total.isClosed && streak.isClosed)
        placeholders.close()
        assertThrows<IllegalStateException> { placeholders.audienceSnapshot("votes:other", Refresh.Live) { _ -> 1 } }
    }
}
