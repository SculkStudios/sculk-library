package studio.sculk.network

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

    // The claim of each key's latest claimant, so finishing and releasing act on it as the responder does.
    private val claimed = ConcurrentHashMap<Int, NetworkNode.Claim>()

    private fun keyed(key: Int) = NetworkNode.AnswerKey("node-a", "type", "$key")

    /** A request or a retry of it claiming [key]; whether this one must run the handler. */
    @Operation
    fun claim(@Param(name = "key") key: Int): Boolean = synchronized(claimed) {
        // Recording the claim with it, so no operation sees a claim whose claimant is not yet known; claim itself already locks.
        val claim = checkNotNull(answers.claim(keyed(key)))
        if (claim.first) claimed[key] = claim
        claim.first
    }

    /** The claimant's handler for [key] finishing, after which no retry runs it. */
    @Operation
    fun finish(@Param(name = "key") key: Int) {
        claimed[key]?.let { answers.finish(it, reply) }
    }

    /** The claimant's handler for [key] ending without having started, so the next retry runs it; nothing once it finished. */
    @Operation
    fun release(@Param(name = "key") key: Int) {
        claimed[key]?.let(answers::release)
    }

    @Test
    fun `claims, answers and cancellations from many threads behave as some order of them made one at a time`() = checkModel(this::class)

    @Test
    fun `retries of one idempotent request racing each other run the handler once`() = checkInterleavings {
        val answers = NetworkNode.Answers()
        val runs = AtomicInteger()
        val retries = List(3) { thread { if (checkNotNull(answers.claim(keyed(0))).first) runs.incrementAndGet() } }
        retries.forEach(Thread::join)
        assertEquals(1, runs.get())
    }
}
