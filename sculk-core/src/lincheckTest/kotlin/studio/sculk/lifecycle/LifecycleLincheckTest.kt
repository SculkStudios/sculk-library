package studio.sculk.lifecycle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.lincheck.checkInterleavings
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@OptIn(SculkExperimental::class)
class LifecycleLincheckTest {
    @Test
    fun `an action registered while another thread enters its phase runs exactly once`() = checkInterleavings {
        val lifecycle = Lifecycle(LifecyclePhase.START)
        val runs = AtomicInteger()
        val registrar = thread { lifecycle.whenReached(LifecyclePhase.READY) { runs.incrementAndGet() } }
        val advancer = thread { lifecycle.advance(LifecyclePhase.READY) }
        registrar.join()
        advancer.join()
        assertEquals(1, runs.get())
    }

    @Test
    fun `a startup action registered while another thread begins shutdown never runs`() = checkInterleavings {
        val lifecycle = Lifecycle(LifecyclePhase.START)
        val runs = AtomicInteger()
        val registrar = thread { lifecycle.whenReached(LifecyclePhase.READY) { runs.incrementAndGet() } }
        val stopper = thread { lifecycle.advance(LifecyclePhase.STOPPING) }
        registrar.join()
        stopper.join()
        assertEquals(0, runs.get())
    }
}
