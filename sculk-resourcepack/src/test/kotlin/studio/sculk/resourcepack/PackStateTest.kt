package studio.sculk.resourcepack

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeExecutor
import java.net.URI
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class PackStateTest {
    private val pack = PackDescriptor(UUID.randomUUID(), URI.create("https://packs.example.com/a.zip"), Sha1.of(byteArrayOf(1)))

    @Test
    fun `the old login finishing its wait cannot release the new login's hold`() = runTest {
        val old = Attempt(pack)
        val replacement = Attempt(pack)
        val join = JoinPack(pack, RequiredPackPolicy.Hold(60.seconds))
        val first = JoinHold()
        val previousWait = async { first.await(listOf(join to old)) }
        yield()
        old.advance(PackState.DISCONNECTED)
        val next = JoinHold()
        val currentWait = async { next.await(listOf(join to replacement)) }
        previousWait.await()
        assertFalse(first.held)
        assertTrue(next.held)
        replacement.advance(PackState.LOADED)
        currentWait.await()
        assertFalse(next.held)
    }

    @Test
    fun `join and configuration waits judge each result against its own offer time`() = runTest {
        for (finished in listOf(4.seconds, 30.seconds)) {
            val clock = TestTimeSource()
            val first = Attempt(pack, clock)
            val second = Attempt(pack, clock)
            val kick = RequiredPackPolicy.Kick("needed", 5.seconds)
            clock += finished
            second.advance(PackState.LOADED)
            clock += 40.seconds - finished
            first.advance(PackState.LOADED)
            val expected = if (finished <= kick.timeout) Verdict.Admit else Verdict.Kick("needed", "TIMED_OUT")
            assertEquals(PackState.LOADED, first.awaitJoin(60.seconds))
            assertEquals(expected, Verdict.of(kick, second.awaitJoin(kick.timeout)))
            assertEquals(PackState.LOADED, first.blockJoin(60.seconds) { true })
            assertEquals(expected, Verdict.of(kick, second.blockJoin(kick.timeout) { true }))
        }
    }

    @Test
    fun `silent join packs share elapsed time without a fresh timeout for later waits`() = runTest {
        val clock = TestTimeSource()
        val attempts = List(2) { Attempt(pack, clock) }
        clock += 60.seconds
        for (attempt in attempts) {
            assertNull(attempt.awaitJoin(60.seconds))
            assertNull(attempt.blockJoin(60.seconds) { error("already expired") })
        }
    }

    @Test
    fun `queued offers and removals cannot follow a newer inline offer or a closed stack`() {
        val executor = FakeExecutor()
        val scope = SculkScope.root("packs", executor) { throw AssertionError(it) }
        val dispatcher = scope.execution.dispatcher(ExecutionContext.Entity(FakeEntity("player")))
        val sent = mutableListOf<String>()
        val newer = PackDescriptor(pack.id, URI.create("https://packs.example.com/b.zip"), pack.sha1)
        var active = true
        val operations = PackOperations(
            active = { active },
            dispatch = { action -> scope.launch(dispatcher) { action() } },
            send = { sent += it.pack.url.path },
            remove = { sent += "removed" },
        )
        try {
            scope.launch(dispatcher) { operations.offer(newer) }
            val old = operations.offer(pack)
            executor.tick()
            assertEquals(PackState.DISCARDED, old.state)
            assertEquals(listOf("/b.zip"), sent)
            scope.launch(dispatcher) { operations.offer(pack) }
            assertTrue(operations.remove(pack.id))
            executor.tick()
            assertEquals(listOf("/b.zip", "/a.zip"), sent)
            operations.offer(newer)
            operations.end(PackState.DISCONNECTED)
            executor.tick()
            assertEquals(PackState.DISCONNECTED, operations.offer(pack).state)
            assertEquals(listOf("/b.zip", "/a.zip"), sent)
            active = false
            assertFalse(operations.remove(pack.id))
        } finally {
            scope.close()
        }
    }

    @Test
    fun `a vanilla answer walks offered, accepted, downloaded, loaded`() {
        val attempt = Attempt(pack)
        listOf(PackState.ACCEPTED, PackState.DOWNLOADED, PackState.LOADED).forEach { assertTrue(attempt.advance(it)) }
        assertEquals(listOf(PackState.OFFERED, PackState.ACCEPTED, PackState.DOWNLOADED, PackState.LOADED), attempt.history)
    }

    @Test
    fun `a terminal state never changes`() {
        val attempt = Attempt(pack)
        attempt.advance(PackState.DECLINED)
        PackState.entries.forEach { assertFalse(attempt.advance(it), "after DECLINED, $it") }
        assertEquals(PackState.DECLINED, attempt.state)
    }

    @Test
    fun `steps backwards, repeats and a late decline are ignored`() {
        assertNull(PackState.DOWNLOADED.next(PackState.ACCEPTED))
        assertNull(PackState.ACCEPTED.next(PackState.ACCEPTED))
        assertNull(PackState.ACCEPTED.next(PackState.DECLINED))
        assertEquals(PackState.DECLINED, PackState.OFFERED.next(PackState.DECLINED))
    }

    @Test
    fun `a cached pack may skip straight to loaded`() {
        assertEquals(PackState.LOADED, PackState.OFFERED.next(PackState.LOADED))
        assertEquals(PackState.LOADED, PackState.ACCEPTED.next(PackState.LOADED))
    }

    @Test
    fun `await returns the terminal state once it arrives`() = runTest {
        val attempt = Attempt(pack)
        val waiting = async { attempt.await(5.seconds) }
        yield()
        attempt.advance(PackState.ACCEPTED)
        attempt.advance(PackState.FAILED_DOWNLOAD)
        assertEquals(SculkResult.success(PackState.FAILED_DOWNLOAD), waiting.await())
        assertEquals(SculkResult.success(PackState.FAILED_DOWNLOAD), attempt.await(1.milliseconds))
    }

    @Test
    fun `await times out with the last state named and leaves the attempt running`() = runTest {
        val attempt = Attempt(pack)
        attempt.advance(PackState.ACCEPTED)
        val failure = assertInstanceOf(SculkFailure.Timeout::class.java, attempt.await(50.milliseconds))
        assertTrue(failure.hint.orEmpty().contains("ACCEPTED"))
        assertTrue(attempt.advance(PackState.LOADED))
    }

    @Test
    fun `a blocking wait sees the terminal state or gives up`() {
        val attempt = Attempt(pack)
        assertNull(attempt.block(10))
        attempt.advance(PackState.LOADED)
        assertEquals(PackState.LOADED, attempt.block(10))
    }

    @Test
    fun `policies admit, hold or kick by the final state`() {
        val kick = RequiredPackPolicy.Kick("<red>Pack needed, <player>: <state>")
        assertEquals(Verdict.Admit, Verdict.of(RequiredPackPolicy.Allow, PackState.DECLINED))
        assertEquals(Verdict.Admit, Verdict.of(RequiredPackPolicy.Hold(), null))
        assertEquals(Verdict.Admit, Verdict.of(kick, PackState.LOADED))
        assertEquals(Verdict.Kick(kick.message, "DECLINED"), Verdict.of(kick, PackState.DECLINED))
        assertEquals(Verdict.Kick(kick.message, "TIMED_OUT"), Verdict.of(kick, null))
        assertEquals(null, RequiredPackPolicy.Allow.waitTime())
        assertEquals(120.seconds, kick.waitTime())
        assertThrows(IllegalArgumentException::class.java) { RequiredPackPolicy.Hold(0.seconds) }
    }

    @Test
    fun `descriptors refuse what a client cannot download and ids separate proxy from server`() {
        assertThrows(IllegalArgumentException::class.java) { PackDescriptor(UUID.randomUUID(), URI.create("file:///pack.zip"), pack.sha1) }
        assertThrows(IllegalArgumentException::class.java) { Sha1.parse("abc") }
        assertEquals(pack.sha1, Sha1.parse(pack.sha1.hex.uppercase()))
        assertEquals(PackIds.server("Shop", "ui"), PackIds.server("Shop", "ui"))
        assertTrue(PackIds.server("Shop", "ui") != PackIds.proxy("Shop", "ui"))
        assertTrue(PackIds.server("Sho", "pui") != PackIds.server("Shop", "ui"))
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", Sha1.of(ByteArray(0)).hex)
    }
}
