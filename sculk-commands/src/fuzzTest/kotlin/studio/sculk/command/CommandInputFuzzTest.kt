@file:OptIn(SculkExperimental::class)

package studio.sculk.command

import com.code_intelligence.jazzer.junit.FuzzTest
import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import studio.sculk.fuzz.text
import studio.sculk.fuzz.withinBudget
import studio.sculk.testkit.FakeCommandSource
import java.math.BigDecimal
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class CommandInputFuzzTest {
    private val source = FakeCommandSource("Steve", permissions = setOf("shop.admin"))
    private val dispatcher = CommandDispatcher().apply {
        register(
            command("shop", "s") {
                literal("buy") {
                    val item = choice("item", mapOf("apple" to 1, "bread" to 2))
                    val count = integer("count", min = 1, max = 64).optional(1)
                    val price = amount("price", min = BigDecimal.ONE, max = BigDecimal("1000000")).optional()
                    val silent = flag("silent", 's')
                    val note = flag("note", BuiltinArgument.StringArgument(ArgumentShape.WORD, 16, null))
                    executes {
                        check(this[item] in 1..2 && this[count] in 1..64)
                        this[price]?.let { check(it >= BigDecimal.ONE && it <= BigDecimal("1000000")) }
                        check(this[note]?.let { it.length <= 16 } ?: true)
                        this[silent]
                    }
                }
                literal("give") {
                    val target = uuid("player")
                    val rate = double("rate", min = 0.0, max = 1.0)
                    val wait = duration("wait", min = 1.seconds, max = 7.days)
                    executes { check(this[rate] in 0.0..1.0 && this[wait] in 1.seconds..7.days && this[target].version() >= 0) }
                }
                literal("say") {
                    val key = key("channel")
                    val quoted = string("title", maxLength = 32)
                    val rest = greedy("message", maxLength = 100)
                    executes { check(key.name.isNotEmpty() && this[quoted].length <= 32 && this[rest].length <= 100) }
                }
                literal("flags") {
                    val all = boolean("all")
                    val count = long("count", min = 0)
                    executes { check(this[count] >= 0 && this[all] in setOf(true, false)) }
                }
            },
        )
    }

    @FuzzTest
    fun `typed lines get an answer and executors see only values in bounds`(input: ByteArray) {
        val line = text(input)
        source.clearMessages()
        withinBudget {
            val result = run { dispatcher.execute(source, line) }
            check(result !is CommandResult.Error) { "An executor saw values outside their bounds, or threw: $result for '$line'" }
            run { dispatcher.suggest(source, line) }
            run { dispatcher.suggest(source, "shop $line") }
        }
        // The reply quotes what the player typed; it must stay text.
        for (part in source.messages.flatMap { it.flatten() }) {
            check(part.clickEvent() == null && part.hoverEvent() == null && part.insertion() == null) {
                "The reply to '$line' made an action: $part"
            }
        }
    }

    private fun Component.flatten(): List<Component> = listOf(this) + children().flatMap { it.flatten() }

    // The dispatcher and these executors never suspend, so the command completes before startCoroutine returns.
    private fun <T> run(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it })
        return checkNotNull(outcome) { "The command suspended." }.getOrThrow()
    }
}
