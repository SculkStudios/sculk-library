package studio.sculk.config

/**
 * File keys are kebab-case: `maxPlayers` is written `max-players`. Names that are already lower
 * case, including ones set with `@SerialName`, are kept.
 */
internal fun kebab(name: String): String = buildString(name.length + 4) {
    name.forEachIndexed { index, char ->
        if (char.isUpperCase()) {
            val previousLower = index > 0 && !name[index - 1].isUpperCase() && name[index - 1] != '-'
            val nextLower = index + 1 < name.length && name[index + 1].isLowerCase()
            if (index > 0 && (previousLower || (nextLower && name[index - 1].isUpperCase()))) append('-')
            append(char.lowercaseChar())
        } else {
            append(char)
        }
    }
}

/**
 * How an enum constant is written: `HARD_CORE` and `hardCore` both become `hard-core`. Reading
 * ignores case and separators, so files written before this rule still load.
 */
internal fun enumName(name: String): String =
    if (name.all { it.isUpperCase() || it.isDigit() || it == '_' }) name.lowercase().replace('_', '-') else kebab(name).lowercase()

/** The name a sealed subtype is selected by in `type:`: its simple name, kebab-cased. */
internal fun typeName(serialName: String): String = kebab(serialName.substringAfterLast('.').substringAfterLast('$'))

internal fun child(path: String, key: String): String = if (path.isEmpty()) key else "$path.$key"

/**
 * The key among [known] that [unknown] most likely meant: one that differs by a typo (at most a third
 * of its letters), or one it extends or shortens by whole words, as `click-cooldown-millis` extends
 * `click-cooldown`. The nearest by edit distance wins; null when none is that close.
 */
internal fun nearestKey(unknown: String, known: Collection<String>): String? {
    val typed = unknown.lowercase()
    val limit = maxOf(1, typed.length / 3)
    return known.asSequence()
        .map { it to editDistance(typed, it) }
        .filter { (key, distance) -> distance <= limit || sharesWords(typed, key) }
        .minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenBy { it.first })
        ?.first
}

private fun sharesWords(a: String, b: String): Boolean {
    val (short, long) = if (a.length <= b.length) a to b else b to a
    return short.isNotEmpty() && (long.startsWith("$short-") || long.endsWith("-$short"))
}

// Optimal string alignment distance: a swap of neighbouring letters, the commonest typo, counts as one edit.
private fun editDistance(a: String, b: String): Int {
    var before = IntArray(b.length + 1)
    var previous = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val current = IntArray(b.length + 1).also { it[0] = i }
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) current[j] = minOf(current[j], before[j - 2] + 1)
        }
        before = previous
        previous = current
    }
    return previous[b.length]
}
