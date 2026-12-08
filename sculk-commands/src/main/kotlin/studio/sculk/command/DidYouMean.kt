package studio.sculk.command

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import studio.sculk.annotation.SculkInternal
import studio.sculk.text.Text

/**
 * The word among [candidates] that [typed] most likely misspells: the nearest by edit distance,
 * at most one edit for a word of up to five letters and two beyond. Null when none is that close,
 * or when [typed] is itself a candidate.
 */
@SculkInternal
public fun closestWord(typed: String, candidates: Collection<String>): String? {
    val word = typed.lowercase()
    if (word.isEmpty() || word in candidates) return null
    val limit = if (word.length <= 5) 1 else 2
    return candidates.map { it to editDistance(word, it.lowercase()) }
        .filter { (_, distance) -> distance <= limit }
        .minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenBy { it.first })
        ?.first
}

// Optimal string alignment distance: a swap of neighbouring letters, the commonest typo, counts as one edit.
private fun editDistance(a: String, b: String): Int {
    val d = Array(a.length + 1) { i ->
        IntArray(b.length + 1) { j ->
            if (i == 0) {
                j
            } else if (j == 0) {
                i
            } else {
                0
            }
        }
    }
    for (i in 1..a.length) {
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
    }
    return d[a.length][b.length]
}

/** [input] with the word at [position] replaced by [word]. */
internal fun replaceWord(input: String, position: Int, word: String): String {
    val end = input.indexOf(' ', position).let { if (it < 0) input.length else it }
    return input.substring(0, position) + word + input.substring(end)
}

/** The line under an error that shows where input went wrong, as vanilla's `<--[HERE]` marker does. */
internal fun errorContext(input: String, position: Int, text: Text, messages: CommandMessages): Component {
    val before = if (position >
        CONTEXT_LENGTH
    ) {
        "..." + input.substring(position - CONTEXT_LENGTH, position)
    } else {
        input.substring(0, position)
    }
    return text.render(messages.errorContext, "before" to before, "after" to input.substring(position))
}

/** The clickable "did you mean" line for [input], which puts `/input` in the chat box. */
@SculkInternal
public fun didYouMean(input: String, text: Text, messages: CommandMessages): Component =
    text.render(messages.didYouMean, "suggestion" to "/$input").clickEvent(ClickEvent.suggestCommand("/$input"))

private const val CONTEXT_LENGTH = 10
