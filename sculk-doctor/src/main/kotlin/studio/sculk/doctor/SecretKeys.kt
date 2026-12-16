package studio.sculk.doctor

/** A YAML key and the keys above it, in lower case. A list adds no key of its own. */
internal class KeyPath(name: String, private val parent: KeyPath?) {
    val name: String = name.lowercase()
    val depth: Int = (parent?.depth ?: 0) + 1

    /** The keys from the top, joined by [separator] and unquoted, which is how [SecretKeys] compares paths. */
    fun joined(separator: String = "."): String {
        val names = ArrayList<String>()
        var at: KeyPath? = this
        while (at != null) {
            names += at.name
            at = at.parent
        }
        return names.asReversed().joinToString(separator)
    }
}

/** Decides which YAML keys hold a secret: by a word in the key, or by the path from the top. */
internal class SecretKeys(private val given: List<String>, private val paths: Set<String>) {
    private val words = given.map { it.lowercase() }.map { squash(it).ifEmpty { it } }.distinct()

    private val wild = paths.filter { ANY in it }.map(::WildPath)

    // Most keys end no secret path, so their own path never has to be built.
    private val ends = paths.mapTo(HashSet()) { it.substringAfterLast('.') }

    fun withoutPaths(): SecretKeys = SecretKeys(given, emptySet())

    fun matches(path: KeyPath): Boolean = named(path.name) || (endsPath(path.name) && (path.joined() in paths || isWild(path)))

    private fun isWild(path: KeyPath): Boolean = wild.isNotEmpty() && path.joined(BETWEEN).let { at -> wild.any { it.matches(at) } }

    /** Whether [key] inside a `{ … }` at [under] is secret, at whatever depth inside it stands. */
    fun matchesWithin(under: KeyPath?, key: String): Boolean {
        val name = key.lowercase()
        if (named(name)) return true
        if (!endsPath(name)) return false
        val start = under?.let { it.joined() + "." }.orEmpty()
        if (paths.any { it.startsWith(start) && (it == start + name || it.endsWith(".$name")) }) return true
        return wild.isNotEmpty() && under?.joined(BETWEEN).let { at -> wild.any { it.matchesWithin(at, name) } }
    }

    private fun endsPath(name: String) = name.substringAfterLast('.') in ends || ANY in ends

    private fun named(name: String): Boolean {
        val plain = squash(name)
        return plain.substringAfterLast('.') in WHOLE || words.any { it in plain || it in name }
    }

    /** A path with [ANY] in it. A dot in the rest may separate two keys or stand in one, as it may in any other path. */
    private class WildPath(path: String) {
        private val parts = path.split('.')
        private val whole = join(parts)
        private val heads = (1 until parts.size).map { join(parts.take(it)) }
        private val tails = parts.indices.map { join(parts.drop(it)) }

        fun matches(path: String) = whole.matches(path)

        /** Whether [key] can end this path somewhere below [under], the top when null. */
        fun matchesWithin(under: String?, key: String): Boolean {
            val from = if (under == null) 0 else heads.indexOfFirst { it.matches(under) } + 1
            return (under == null || from > 0) && tails.drop(from).any { it.matches(key) }
        }

        // A list adds no key, so an entry of one stands right under the list: an ANY may match no key at all.
        private fun join(parts: List<String>): Regex {
            val named = parts.indexOfFirst { it != ANY }
            if (named < 0) return Regex("[^$BETWEEN]*(?:$SEPARATOR[^$BETWEEN]*){0,${parts.size - 1}}")
            return Regex(
                buildString {
                    repeat(named) { append("(?:[^$BETWEEN]*$SEPARATOR)?") }
                    append(Regex.escape(parts[named]))
                    parts.drop(named + 1).forEach {
                        append(if (it == ANY) "(?:$SEPARATOR[^$BETWEEN]*)?" else SEPARATOR + Regex.escape(it))
                    }
                },
            )
        }
    }

    companion object {
        /** A key of any name, in [path]'s result; a name in quotes keeps its `*`. */
        private const val ANY = "\u0001"
        private const val BETWEEN = "\u0000"
        private const val SEPARATOR = "[.$BETWEEN]"

        // Inside a longer name they mean something else, as in `compass` or `author`.
        private val WHOLE = setOf("pass", "license", "licence", "auth", "jwt")
        private val SEPARATORS = Regex("[-_\\s]+")

        // `license_key`, `license-key` and `licensekey` are one word.
        private fun squash(word: String) = word.replace(SEPARATORS, "")

        /**
         * [path] as [KeyPath.joined] writes it: list indices left out and quoted keys unquoted, as a Sculk configuration
         * quotes `servers."play.example.org".dsn`. A key that is only a `*` outside quotes becomes [ANY].
         */
        fun path(path: String): String = buildString {
            var at = 0
            while (at < path.length) {
                val char = path[at]
                val index = if (char == '[') path.indexOf(']', at) else -1
                when {
                    index > at && path.substring(at + 1, index).let { it == "*" || it.all(Char::isDigit) } -> at = index + 1

                    char == '"' && (at == 0 || path[at - 1] == '.') -> {
                        at++
                        while (at < path.length && path[at] != '"') {
                            if (path[at] == '\\' && at + 1 < path.length) at++
                            append(path[at++])
                        }
                        at++
                    }

                    char == '*' && (at == 0 || path[at - 1] == '.') && (at + 1 == path.length || path[at + 1] in ".[") -> {
                        append(ANY)
                        at++
                    }

                    else -> {
                        append(char)
                        at++
                    }
                }
            }
        }.lowercase()
    }
}
