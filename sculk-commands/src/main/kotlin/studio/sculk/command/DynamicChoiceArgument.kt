package studio.sculk.command

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable

/**
 * One of the words [choices] gives for the sender, ignoring case, read as its value. The words
 * change with the sender and over time, so the client receives a plain word and the server checks
 * it; a refused word is explained as it is typed. [choices] runs on the thread that parses or
 * suggests and must not block. A word that is not a word as [ArgumentShape.WORD] reads it can
 * never be typed and is left out.
 */
@OptIn(SculkExperimental::class)
@SculkStable
public class DynamicChoiceArgument<T : Any> private constructor(
    private val choices: (CommandSource) -> Map<String, T>,
    private val gate: CommandGate?,
) : ArgumentType<T> {
    internal constructor(choices: (CommandSource) -> Map<String, T>) : this(choices, null)

    override val shape: ArgumentShape get() = ArgumentShape.WORD

    override val expected: String get() = "one of the values offered"

    override fun parse(text: String, source: CommandSource): SculkResult<T> {
        if (gate?.isOpen == false) {
            // The choices may read what the gate waits for; the gated executor answers before any body reads this value.
            @Suppress("UNCHECKED_CAST")
            return SculkResult.success(UnresolvedArgument as T)
        }
        val words = words(source)
        return words[text.lowercase()]?.let { SculkResult.success(it) }
            ?: SculkFailure.InvalidInput("argument", "one of ${words.keys.sorted().joinToString().ifEmpty { "nothing yet" }}", "'$text'")
    }

    override fun suggest(suggestions: Suggestions) {
        if (gate?.isOpen == false) return
        suggestions.addAll(words(suggestions.source).keys)
    }

    /** These choices behind [gate]. */
    internal fun gated(gate: CommandGate): DynamicChoiceArgument<T> = DynamicChoiceArgument(choices, gate)

    private fun words(source: CommandSource): Map<String, T> = choices(source).filterKeys(::isUnquotedWord).mapKeys { it.key.lowercase() }
}
