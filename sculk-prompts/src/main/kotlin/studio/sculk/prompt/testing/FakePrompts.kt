package studio.sculk.prompt.testing

import kotlinx.coroutines.CompletableDeferred
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.prompt.ChoiceQuestion
import studio.sculk.prompt.ConfirmQuestion
import studio.sculk.prompt.PromptQuestion
import studio.sculk.prompt.Prompts
import studio.sculk.prompt.TextQuestion
import studio.sculk.task.Answer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [Prompts] without a server: every question waits in [open] until the test answers it as the player would.
 * Answers go through the same rules a server applies: a text answer the question refuses leaves it open, and an
 * option the question does not offer throws. A second question to a player replaces the one they had open, which
 * ends with [Answer.Reason.REPLACED]. The timeout is not modelled; cancel with [Answer.Reason.TIMED_OUT].
 * The players in [bedrock] are asked through Bedrock forms, as [Prompts.usesBedrockForms] answers. `FakePlayer` in
 * `sculk-testkit-paper` is a player to ask.
 *
 * ```kotlin
 * val prompts = FakePrompts()
 * val name = async { prompts.text(player, "<primary>Name?") }
 * prompts.texts.single().answer("Daisy")
 * assertEquals(Answer.Given("Daisy"), name.await())
 * ```
 */
@SculkExperimental
public class FakePrompts(bedrock: Collection<UUID> = emptyList()) : Prompts {
    /** The players asked through Bedrock forms; add one as they would join from Bedrock. */
    public val bedrock: MutableSet<UUID> = ConcurrentHashMap.newKeySet<UUID>().apply { addAll(bedrock) }

    override fun usesBedrockForms(player: Player): Boolean = player.uniqueId in bedrock

    /** One question asked of [player], still open until answered or cancelled. */
    @SculkExperimental
    public sealed class Asked<T>(public val player: UUID, public open val question: PromptQuestion<T>) {
        internal val outcome = CompletableDeferred<Answer<T>>()

        /** How it ended; null while it is open. */
        @Volatile public var settled: Answer<T>? = null
            private set

        /** Whether it was answered or cancelled. */
        public val isSettled: Boolean get() = outcome.isCompleted

        /** Ends it with [reason], as the player closing or leaving would. Returns false when it already ended. */
        public fun cancel(reason: Answer.Reason): Boolean = settle(Answer.Cancelled(reason))

        protected fun give(value: T) {
            check(settle(Answer.Given(value))) { "this question was already answered or cancelled" }
        }

        private fun settle(answer: Answer<T>): Boolean = synchronized(this) {
            if (outcome.isCompleted) return false
            settled = answer
            outcome.complete(answer)
        }
    }

    /** A text question. */
    @SculkExperimental
    public class AskedText internal constructor(player: UUID, override val question: TextQuestion) : Asked<String>(player, question) {
        /** Answers [text] and returns null, or returns the problem the question shows and stays open. */
        public fun answer(text: String): String? {
            question.problem(text)?.let { return it }
            give(text)
            return null
        }
    }

    /** A yes or no question. */
    @SculkExperimental
    public class AskedConfirm internal constructor(player: UUID, override val question: ConfirmQuestion) :
        Asked<Boolean>(player, question) {
        /** Presses yes for true, no for false. */
        public fun answer(yes: Boolean) {
            give(yes)
        }
    }

    /** A question offering options. */
    @SculkExperimental
    public class AskedChoice<T> internal constructor(player: UUID, override val question: ChoiceQuestion<T>) : Asked<T>(player, question) {
        /** Picks the option at [index]; throws [IllegalArgumentException] for an index the question does not show. */
        public fun pick(index: Int) {
            require(index in question.options.indices) { "the question offers ${question.options.size} options, not one at $index" }
            give(question.options[index].value)
        }

        /** Picks the option holding [value]; throws [IllegalArgumentException] when no option holds it. */
        public fun pickValue(value: T) {
            val index = question.options.indexOfFirst { it.value == value }
            require(index >= 0) { "no option holds $value" }
            pick(index)
        }
    }

    private val all: MutableList<Asked<*>> = CopyOnWriteArrayList()

    /** Every question asked, oldest first. */
    public val asked: List<Asked<*>> get() = all.toList()

    /** The questions not yet answered or cancelled, oldest first. */
    public val open: List<Asked<*>> get() = all.filterNot { it.isSettled }

    /** The open text questions. */
    public val texts: List<AskedText> get() = open.filterIsInstance<AskedText>()

    /** The open yes or no questions. */
    public val confirms: List<AskedConfirm> get() = open.filterIsInstance<AskedConfirm>()

    /** The open questions offering options. */
    public val choices: List<AskedChoice<*>> get() = open.filterIsInstance<AskedChoice<*>>()

    override suspend fun text(player: Player, question: TextQuestion): Answer<String> = wait(AskedText(player.uniqueId, question))

    override suspend fun confirm(player: Player, question: ConfirmQuestion): Answer<Boolean> = wait(AskedConfirm(player.uniqueId, question))

    override suspend fun <T> choose(player: Player, question: ChoiceQuestion<T>): Answer<T> = wait(AskedChoice(player.uniqueId, question))

    /** Every question asked and how it stands, one per line, for a snapshot assertion. */
    public fun snapshot(): String = all.joinToString("\n") { asked ->
        val kind = when (asked) {
            is AskedText -> "text"
            is AskedConfirm -> "confirm"
            is AskedChoice<*> -> "choose(${asked.question.options.size})"
        }
        val state = when (val outcome = asked.settled) {
            null -> "open"
            is Answer.Given -> "answered ${outcome.value}"
            is Answer.Cancelled -> "cancelled ${outcome.reason}"
        }
        "$kind '${asked.question.title}' -> $state"
    }

    // Cancelling the caller ends the question as closing the surface would.
    private suspend fun <T> wait(asked: Asked<T>): Answer<T> {
        open.filter { it.player == asked.player }.forEach { it.cancel(Answer.Reason.REPLACED) }
        all += asked
        try {
            return asked.outcome.await()
        } finally {
            asked.cancel(Answer.Reason.CLOSED)
        }
    }
}
