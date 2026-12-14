package studio.sculk.playerdata

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class ReadyTest {
    @Test
    fun `a ready handler runs once per session at join, and at once for players already playing when it is added`() = harness {
        store.put(steve, Profile(coins = 40))
        val profiles = profiles()
        profiles.join(steve).getOrThrow()
        val seen = CopyOnWriteArrayList<Pair<UUID, Long>>()
        profiles.onReady(scope) { id, profile -> seen += id to profile.coins }
        assertEquals(listOf(steve to 40L), seen, "steve was already playing")

        profiles.join(alex).getOrThrow()
        assertEquals(listOf(steve to 40L, alex to 0L), seen)
        profiles.update(steve) { it.copy(coins = 41) }
        profiles.quit(steve)
        profiles.join(steve).getOrThrow()
        assertEquals(listOf(steve to 40L, alex to 0L, steve to 41L), seen, "a new session is ready again")
    }

    @Test
    fun `a ready handler that throws is reported and the handlers after it still run`() = harness {
        val profiles = profiles()
        val ran = AtomicInteger()
        profiles.onReady(scope) { _, _ -> error("a broken welcome message") }
        profiles.onReady(scope) { _, _ -> ran.incrementAndGet() }
        profiles.join(steve).getOrThrow()

        assertEquals(1, ran.get())
        val reported = assertInstanceOf(SculkFailure.OperationFailed::class.java, failures.single())
        assertTrue("a broken welcome message" in reported.message, reported.message)
    }

    @Test
    fun `a ready handler stops with its scope, its handle and the data`() = harness {
        val profiles = profiles()
        val ran = AtomicInteger()
        val handlers = scope.child("handlers")
        profiles.onReady(handlers) { _, _ -> ran.incrementAndGet() }
        handlers.close()
        profiles.onReady(scope) { _, _ -> ran.incrementAndGet() }.close()
        profiles.join(steve).getOrThrow()
        assertEquals(0, ran.get())

        profiles.onReady(scope) { _, _ -> ran.incrementAndGet() }
        assertEquals(1, ran.get())
        profiles.close()
        profiles.onReady(scope) { _, _ -> ran.incrementAndGet() }
        assertEquals(1, ran.get(), "a closed data runs no handler")
    }
}
