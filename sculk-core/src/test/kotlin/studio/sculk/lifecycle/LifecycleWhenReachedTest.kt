package studio.sculk.lifecycle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental

@OptIn(SculkExperimental::class)
class LifecycleWhenReachedTest {
    @Test
    fun `an action for a phase not yet entered runs when it is entered`() {
        val lifecycle = Lifecycle()
        val seen = mutableListOf<String>()
        lifecycle.advance(LifecyclePhase.LOAD)

        lifecycle.whenReached(LifecyclePhase.READY) { seen += "ready" }
        assertEquals(emptyList<String>(), seen)
        lifecycle.advance(LifecyclePhase.READY)

        assertEquals(listOf("ready"), seen)
    }

    @Test
    fun `an action for a phase already entered or passed runs at once on the calling thread`() {
        val lifecycle = Lifecycle()
        lifecycle.advance(LifecyclePhase.READY)
        val threads = mutableListOf<Thread>()

        lifecycle.whenReached(LifecyclePhase.READY) { threads += Thread.currentThread() }
        lifecycle.whenReached(LifecyclePhase.START) { threads += Thread.currentThread() }

        assertEquals(listOf(Thread.currentThread(), Thread.currentThread()), threads)
    }

    @Test
    fun `an action runs once, however many phases are entered afterwards`() {
        val lifecycle = Lifecycle()
        var runs = 0
        lifecycle.whenReached(LifecyclePhase.START) { runs++ }

        LifecyclePhase.entries.forEach(lifecycle::advance)

        assertEquals(1, runs)
    }

    @Test
    fun `a startup action never runs once shutdown has begun`() {
        val registeredEarly = Lifecycle()
        val late = Lifecycle()
        val seen = mutableListOf<String>()
        registeredEarly.whenReached(LifecyclePhase.READY) { seen += "early" }

        registeredEarly.advance(LifecyclePhase.STOPPING)
        late.advance(LifecyclePhase.STOPPING)
        late.whenReached(LifecyclePhase.READY) { seen += "late" }
        late.whenReached(LifecyclePhase.STOPPING) { seen += "stopping" }

        assertEquals(listOf("stopping"), seen)
    }
}
