package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import studio.sculk.chat.ChatChannel
import studio.sculk.chat.ChatFilters
import studio.sculk.chat.ChatFormat
import studio.sculk.chat.FilterResult
import studio.sculk.chat.testing.FakeChat
import studio.sculk.chat.testing.FakeChatPlayer
import studio.sculk.chat.testing.FakeDelivery
import studio.sculk.testkit.FakeClock
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * One chat message through the same pipeline as Paper's chat renderer: anti-spam, link and word
 * filters, mention detection, and the channel format rendered for each of 50 readers, staff seeing
 * their own. Senders rotate and the clock moves a second per message, so anti-spam lets each through.
 */
@State(Scope.Benchmark)
class ChatBenchmark {
    private val clock = FakeClock()
    private lateinit var chat: FakeChat
    private val players = List(READERS) { FakeChatPlayer(UUID(0, it.toLong()), "Player$it", if (it % 10 == 0) setOf("chat.staff") else emptySet()) }
    private var sent = 0

    @Setup
    fun setUp() {
        val format = ChatFormat { _, viewer ->
            if (viewer?.hasPermission("chat.staff") == true) "<muted>[G]</muted> <sender>: <message>" else "<sender><muted>:</muted> <message>"
        }
        chat = FakeChat(defaultChannel = ChatChannel("global", format), clock = clock)
        chat.filter(ChatFilters.antiSpam(clock = clock))
        chat.filter(ChatFilters.links())
        chat.filter({ input -> if ("forbidden" in input.text) FilterResult.Block("Not that word.") else FilterResult.Allow })
        players.forEach(chat::connect)
        check(message().blocked == null) { "the benchmark message was blocked" }
    }

    @Benchmark
    fun message(): FakeDelivery {
        clock.advance(1.seconds)
        val sender = players[sent++ % READERS]
        return chat.chat(sender.id, "hey @Player${(sent + 1) % READERS}, the shop at spawn sells diamonds for ${sent % 97} coins today")
    }

    private companion object {
        const val READERS = 50
    }
}
