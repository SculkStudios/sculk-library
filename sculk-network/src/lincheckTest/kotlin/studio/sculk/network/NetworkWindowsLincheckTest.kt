package studio.sculk.network

import kotlinx.coroutines.CompletableDeferred
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.lincheck.checkInterleavings
import studio.sculk.lincheck.checkModel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@Param(name = "id", gen = IntGen::class, conf = "0:2")
class ReplayWindowLincheckTest {
    // Room for two sightings, so a scenario reaches the full window as well as repeats.
    private val window = NetworkNode.ReplayWindow(windowMillis = 1_000, capacity = 2)

    /** A frame from one sender arriving at [at] seconds; ids repeat, as a replayed frame's would. */
    @Operation
    fun sight(@Param(name = "id") id: Int, @Param(gen = IntGen::class, conf = "0:3") at: Int): String =
        window.sight("node-a", id.toLong(), at * 1_000L).name

    @Test
    fun `sightings from many threads behave as some order of them made one at a time`() = checkModel(this::class)

    @Test
    fun `a frame delivered on several threads at once is accepted once`() = checkInterleavings {
        val window = NetworkNode.ReplayWindow(windowMillis = 1_000, capacity = 16)
        val accepted = AtomicInteger()
        val receivers = List(3) { thread { if (window.sight("node-a", 7, 0) == NetworkNode.Sighting.FIRST) accepted.incrementAndGet() } }
        receivers.forEach(Thread::join)
        assertEquals(1, accepted.get())
    }
}

@Param(name = "key", gen = IntGen::class, conf = "0:1")
class IdempotencyAnswersLincheckTest {
    private val answers = NetworkNode.Answers()
    private val reply = NetworkNode.Reply(FrameKind.RESPONSE, byteArrayOf(1))

    // The answer each key's latest claimant holds, so finishing and abandoning act on a claimed answer as the responder does.
    private val claimed = ConcurrentHashMap<Int, CompletableDeferred<NetworkNode.Reply>>()

    /** A request or a retry of it claiming [key]; whether this one must run the handler. */
    @Operation
    fun claim(@Param(name = "key") key: Int): Boolean = synchronized(claimed) {
        // Recording the claim with it, so no operation sees a claim whose claimant is not yet known; claim itself already locks.
        val (answer, first) = answers.claim("node-a/type/$key")
        if (first) claimed[key] = answer
        first
    }

    /** The claimant's handler for [key] finishing; whether that answered it. */
    @Operation
    fun finish(@Param(name = "key") key: Int): Boolean = claimed[key]?.complete(reply) ?: false

    /** The claimant's handler for [key] being cancelled, so the next retry runs it again; whether that cancelled it. */
    @Operation
    fun abandon(@Param(name = "key") key: Int): Boolean {
        val answer = claimed[key] ?: return false
        answer.cancel()
        return answer.isCancelled
    }

    @Test
    fun `claims, answers and cancellations from many threads behave as some order of them made one at a time`() = checkModel(this::class)

    @Test
    fun `retries of one idempotent request racing each other run the handler once`() = checkInterleavings {
        val answers = NetworkNode.Answers()
        val runs = AtomicInteger()
        val retries = List(3) { thread { if (answers.claim("node-a/type/key").second) runs.incrementAndGet() } }
        retries.forEach(Thread::join)
        assertEquals(1, runs.get())
    }
}
