package studio.sculk.doctor

/** A YAML key and the keys above it, in lower case. A list adds no key of its own. */
internal class KeyPath(name: String, private val parent: KeyPath?) {
    val name: String = name.lowercase()
    val depth: Int = (parent?.depth ?: 0) + 1

    /** The keys from the top, joined by dots and unquoted, which is how [SecretKeys] compares paths. */
    fun joined(): String {
        val names = ArrayList<String>()
        var at: KeyPath? = this
        while (at != null) {
            names += at.name
            at = at.parent
        }
        return names.asReversed().joinToString(".")
    }
}

/** Decides which YAML keys hold a secret: by a word in the key, or by the path from the top. */
internal class SecretKeys(private val given: List<String>, private val paths: Set<String>) {
    private val words = given.map { it.lowercase() }.map { squash(it).ifEmpty { it } }.distinct()

    // Most keys end no secret path, so their own path never has to be built.
    private val ends = paths.mapTo(HashSet()) { it.substringAfterLast('.') }

    fun withoutPaths(): SecretKeys = SecretKeys(given, emptySet())

    fun matches(path: KeyPath): Boolean = named(path.name) || (endsPath(path.name) && path.joined() in paths)

    /** Whether [key] inside a `{ … }` at [under] is secret, at whatever depth inside it stands. */
    fun matchesWithin(under: KeyPath?, key: String): Boolean {
        val name = key.lowercase()
        if (named(name)) return true
        if (!endsPath(name)) return false
        val start = under?.let { it.joined() + "." }.orEmpty()
        return paths.any { it.startsWith(start) && (it == start + name || it.endsWith(".$name")) }
    }

    private fun endsPath(name: String) = name.substringAfterLast('.') in ends

    private fun named(name: String): Boolean {
        val plain = squash(name)
        return plain.substringAfterLast('.') in WHOLE || words.any { it in plain || it in name }
    }

    companion object {
        // Inside a longer name they mean something else, as in `compass` or `author`.
        private val WHOLE = setOf("pass", "license", "licence", "auth", "jwt")
        private val SEPARATORS = Regex("[-_\\s]+")

        // `license_key`, `license-key` and `licensekey` are one word.
        private fun squash(word: String) = word.replace(SEPARATORS, "")

        /**
         * [path] as [KeyPath.joined] writes it: list indices left out and quoted keys unquoted, as a Sculk configuration
         * quotes `servers."play.example.org".dsn`.
         */
        fun path(path: String): String = buildString {
            var at = 0
            while (at < path.length) {
                val char = path[at]
                val index = if (char == '[') path.indexOf(']', at) else -1
                when {
                    index > at && path.substring(at + 1, index).all(Char::isDigit) -> at = index + 1

                    char == '"' && (at == 0 || path[at - 1] == '.') -> {
                        at++
                        while (at < path.length && path[at] != '"') {
                            if (path[at] == '\\' && at + 1 < path.length) at++
                            append(path[at++])
                        }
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
