@file:OptIn(SculkExperimental::class)

package studio.sculk.placeholder

import net.kyori.adventure.audience.Audience
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.getOrNull
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor

/** Invalidating one audience or pair: what it reaches, and what it costs with a full cache. */
class TargetedInvalidationTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw it }

    @AfterEach
    fun close() = scope.close()

    /** An audience kept under itself, as the console is, counting how often a cache compares it. */
    private class Counted(private val id: Int, private val compared: IntArray) : Audience {
        override fun equals(other: Any?): Boolean {
            compared[0]++
            return other is Counted && other.id == id
        }

        override fun hashCode(): Int = id * SPREAD

        private companion object {
            // Spreads the ids over a map's buckets, so that no comparison is owed to a collision.
            const val SPREAD = -1640531527
        }
    }

    @Test
    fun `invalidating one audience of a tag without arguments looks only at that audience`() {
        val compared = IntArray(1)
        val placeholders = PlaceholderRegistry(scope, FakeClock())
        var computed = 0
        val balance = placeholders.audience("shop:balance", Refresh.UntilInvalidated) { ++computed }
        val audiences = List(1_000) { Counted(it, compared) }
        audiences.forEach { balance.value(it) }
        compared[0] = 0
        balance.invalidate(Counted(500, compared))
        assertTrue(compared[0] <= MOST_COMPARED, "compared ${compared[0]} audiences of 1000")
        assertEquals(1_001, balance.value(audiences[500]).getOrNull())
        assertEquals(500, balance.value(audiences[499]).getOrNull(), "nobody else's value is stale")
    }

    @Test
    fun `invalidating one pair of a tag without arguments looks only at that pair`() {
        val compared = IntArray(1)
        val placeholders = PlaceholderRegistry(scope, FakeClock())
        var computed = 0
        val relation = placeholders.relational("team:relation", Refresh.UntilInvalidated) { ++computed }
        val audiences = List(32) { Counted(it, compared) }
        for (viewer in audiences) for (target in audiences) relation.value(viewer, target)
        compared[0] = 0
        relation.invalidate(audiences[3], audiences[4])
        assertTrue(compared[0] <= MOST_COMPARED, "compared ${compared[0]} audiences of ${audiences.size * audiences.size} pairs")
        assertEquals(1_025, relation.value(audiences[3], audiences[4]).getOrNull())
        assertEquals(4 * 32 + 4, relation.value(audiences[4], audiences[3]).getOrNull(), "the other way round is another pair")
    }

    @Test
    fun `invalidating one audience reaches its values for every list of arguments, given or left out`() {
        val stat = PlaceholderArgument.text("stat").optional("kills")
        val placeholders = PlaceholderRegistry(scope, FakeClock())
        var computed = 0
        val stats = placeholders.audience("stats:own", Refresh.UntilInvalidated, arguments = listOf(stat)) { ++computed }
        val steve = Viewer("Steve")
        val lists = listOf(emptyList(), listOf("kills"), listOf("deaths"))
        assertEquals(listOf(1, 2, 3), lists.map { stats.value(steve, it).getOrNull() })
        stats.invalidate(steve)
        assertEquals(listOf(4, 5, 6), lists.map { stats.value(steve, it).getOrNull() })
    }

    @Test
    fun `a player's snapshot invalidated during its first load is loaded again, and no other player's`() {
        val loads = mutableListOf<String>()
        val steve = Viewer("Steve")
        val alex = Viewer("Alex")
        val placeholders = PlaceholderRegistry(scope, FakeClock())
        val profiles = placeholders.audienceSnapshot("shop:profile", Refresh.UntilInvalidated) { id ->
            if (id == steve.uniqueId) "steve ${loads.size}".also(loads::add) else "alex ${loads.size}".also(loads::add)
        }
        profiles.read(steve.uniqueId)
        profiles.read(alex.uniqueId)
        profiles.invalidate(steve.uniqueId)
        repeat(2) {
            executor.tick(3)
            profiles.read(steve.uniqueId)
            profiles.read(alex.uniqueId)
        }
        executor.tick(3)
        assertEquals(listOf("steve", "alex", "steve"), loads.map { it.substringBefore(' ') })
    }

    @Test
    fun `a full cache forgets the audience neither read nor invalidated for longest`() {
        val placeholders = PlaceholderRegistry(scope, FakeClock(), cacheSize = 2)
        val computed = mutableListOf<String>()
        val balance = placeholders.audience("shop:balance", Refresh.UntilInvalidated) { (audience as Viewer).name.also(computed::add) }
        val (steve, alex, sam) = listOf("Steve", "Alex", "Sam").map(::Viewer)
        balance.value(steve)
        balance.value(alex)
        balance.invalidate(steve)
        balance.value(sam)
        assertEquals(listOf("Steve", "Alex", "Sam"), computed)
        balance.value(alex)
        assertEquals(listOf("Steve", "Alex", "Sam", "Alex"), computed, "Alex was forgotten, not Steve")
    }

    private companion object {
        // The lookups of the kept and the running value, each an equality check or two.
        const val MOST_COMPARED = 8
    }
}
