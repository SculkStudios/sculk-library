package studio.sculk.execution

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.lifecycle.Lifecycle
import studio.sculk.lifecycle.LifecyclePhase

@OptIn(SculkExperimental::class)
class LifecycleAwaitTest {
    @Test
    fun `awaiting a phase already entered returns at once`() = runTest {
        val lifecycle = Lifecycle(LifecyclePhase.READY)

        lifecycle.await(LifecyclePhase.START)
    }

    @Test
    fun `awaiting a phase resumes when another caller enters it`() = runTest {
        val lifecycle = Lifecycle(LifecyclePhase.LOAD)
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { lifecycle.await(LifecyclePhase.READY) }
        assertFalse(waiter.isCompleted)

        lifecycle.advance(LifecyclePhase.READY)
        waiter.await()

        assertTrue(waiter.isCompleted)
    }

    @Test
    fun `awaiting a startup phase ends the waiter quietly when shutdown begins first`() = runTest {
        val lifecycle = Lifecycle(LifecyclePhase.LOAD)
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { lifecycle.await(LifecyclePhase.READY) }

        lifecycle.advance(LifecyclePhase.STOPPING)
        waiter.join()

        assertTrue(waiter.isCancelled)
    }

    @Test
    fun `a waiter cancelled before its phase is entered is not resumed by it`() = runTest {
        val lifecycle = Lifecycle(LifecyclePhase.LOAD)
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { lifecycle.await(LifecyclePhase.READY) }

        waiter.cancel()
        lifecycle.advance(LifecyclePhase.READY)
        waiter.join()

        assertTrue(waiter.isCancelled)
    }
}
