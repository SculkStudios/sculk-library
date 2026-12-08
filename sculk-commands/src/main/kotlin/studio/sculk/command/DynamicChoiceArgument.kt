package studio.sculk.command

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkStable

/**
 * One of the words [choices] gives for the sender, ignoring case, read as its value. The words
 * change with the sender and over time, so the client receives a plain word and the server checks
 * it; a refused word is explained as it is typed. [choices] runs on the thread that parses or
 * suggests and must not block. A word that is not a word as [ArgumentShape.WORD] reads it can
 * never be typed and is left out.
 */
@SculkStable
public class DynamicChoiceArgument<T : Any> internal constructor(private val choices: (CommandSource) -> Map<String, T>) : ArgumentType<T> {
    override val shape: ArgumentShape get() = ArgumentShape.WORD

    override val expected: String get() = "one of the values offered"

    override fun parse(text: String, source: CommandSource): SculkResult<T> {
        val words = words(source)
        return words[text.lowercase()]?.let { SculkResult.success(it) }
            ?: SculkFailure.InvalidInput("argument", "one of ${words.keys.sorted().joinToString().ifEmpty { "nothing yet" }}", "'$text'")
    }

    override fun suggest(suggestions: Suggestions) {
        suggestions.addAll(words(suggestions.source).keys)
    }

    private fun words(source: CommandSource): Map<String, T> = choices(source).filterKeys(::isUnquotedWord).mapKeys { it.key.lowercase() }
}
