package studio.sculk.command

import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.lincheck.blocking
import studio.sculk.lincheck.checkInterleavings
import studio.sculk.lincheck.checkModel
import studio.sculk.lincheck.checkStress
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.text.Text
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.minutes

private val quiet = CommandMessages(cooldown = "", confirm = "")

// Fresh senders per test instance: Lincheck builds one per invocation, so no sender keeps the messages of earlier ones.
private fun senders(): List<FakeCommandSource> = List(2) { FakeCommandSource("Player$it") }

private fun resetContext(sender: FakeCommandSource, input: String, clock: FakeClock): CommandContext =
    CommandContext(sender, input, "reset", emptyMap(), Text.DEFAULT, quiet, clock)

@Param(name = "sender", gen = IntGen::class, conf = "0:1")
class CooldownLincheckTest {
    private val clock = FakeClock()
    private val store = MemoryCooldownStore()

    init {
        // Sender 0's first window has passed, so the next start sweeps it while others race to start.
        blocking { store.start("sender-0", WINDOW, clock) }
        clock.advance(2.minutes)
    }

    @Operation
    suspend fun start(@Param(name = "sender") sender: Int): Long? = store.start("sender-$sender", WINDOW, clock)?.inWholeSeconds

    @Test
    fun `starts from many threads behave as some order of them run one at a time, so one window starts per sender`() =
        checkModel(this::class)

    @Test
    fun `starts under real thread contention behave as some order of them run one at a time`() = checkStress(this::class)

    private companion object {
        val WINDOW = 1.minutes
    }
}

@Param(name = "sender", gen = IntGen::class, conf = "0:1")
@Param(name = "input", gen = IntGen::class, conf = "0:1")
class ConfirmationLincheckTest {
    private val confirmation = Confirmation(1.minutes)
    private val clock = FakeClock()
    private val senders = senders()

    @Operation
    suspend fun run(@Param(name = "sender") sender: Int, @Param(name = "input") input: Int): Boolean {
        var proceeded = false
        confirmation.intercept(resetContext(senders[sender], "reset $input", clock)) { proceeded = true }
        return proceeded
    }

    // Also the regression test for two identical requests that both missed the pending one and both returned unconfirmed,
    // when it was taken and replaced in two steps; this finds that in seconds.
    @Test
    fun `requests from many threads behave as some order of them run one at a time`() = checkModel(this::class, invocations = 50)

    @Test
    fun `one pending request is confirmed at most once however many confirmations race`() = checkInterleavings {
        val confirmation = Confirmation(1.minutes)
        val clock = FakeClock()
        val proceeded = AtomicInteger()
        val sender = senders()[0]
        val request = {
            blocking {
                confirmation.intercept(resetContext(sender, "reset", clock)) { proceeded.incrementAndGet() }
            }
        }
        request()
        val racers = List(2) { thread { request() } }
        racers.forEach(Thread::join)
        assertEquals(1, proceeded.get())
    }
}
