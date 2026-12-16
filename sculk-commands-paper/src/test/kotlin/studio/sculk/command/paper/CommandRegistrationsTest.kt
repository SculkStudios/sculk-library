package studio.sculk.command.paper

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.command.command
import studio.sculk.getOrThrow

@OptIn(ExperimentalCoroutinesApi::class)
class CommandRegistrationsTest {
    private val old = command("old") { executes {} }
    private val added = command("new") { executes {} }
    private var rebuilds = 0
    private var later = 0
    private var onRebuild: () -> SculkResult<Unit> = { SculkResult.success(Unit) }

    private fun TestScope.registrations() = CommandRegistrations(
        StandardTestDispatcher(testScheduler),
        rebuild = {
            rebuilds++
            onRebuild()
        },
        rebuildLater = { later++ },
    ).apply {
        add(listOf(old))
        published = true
    }

    @Test
    fun `a caller cancelled before the rebuild adds nothing and rebuilds nothing`() = runTest {
        val registrations = registrations()
        val adding = launch(start = CoroutineStart.UNDISPATCHED) { registrations.addLive(listOf(added)) }
        adding.cancel()
        runCurrent()
        assertEquals(listOf(old), registrations.specs)
        assertEquals(0 to 0, rebuilds to later)
    }

    @Test
    fun `a caller cancelled once the tree is rebuilt has its commands taken out again`() = runTest {
        val registrations = registrations()
        val adding = launch(start = CoroutineStart.UNDISPATCHED) { registrations.addLive(listOf(added, old)) }
        onRebuild = {
            adding.cancel()
            SculkResult.success(Unit)
        }
        runCurrent()
        assertEquals(listOf(old), registrations.specs)
        assertEquals(1 to 1, rebuilds to later)
    }

    @Test
    fun `a refused or failed rebuild leaves the commands as they were`() = runTest {
        val registrations = registrations()
        onRebuild = { SculkFailure.UnsupportedCapability("reloading data packs", "refused") }
        assertTrue(registrations.addLive(listOf(added)) is SculkFailure)
        onRebuild = { error("a broken data pack") }
        assertTrue(runCatching { registrations.addLive(listOf(added)) }.isFailure)
        assertEquals(listOf(old), registrations.specs)
        // A refusal read nothing; a rebuild that threw may have, so the tree is built again without the batch.
        assertEquals(1, later)
    }

    @Test
    fun `closing a handle removes its own registration of a spec and no other`() = runTest {
        val registrations = registrations()
        val handle = async { registrations.addLive(listOf(added, old)).getOrThrow() }.await()
        assertEquals(listOf(old, added, old), registrations.specs)
        handle.close()
        handle.close()
        assertEquals(listOf(old), registrations.specs)
        assertEquals(1, later)
    }
}
