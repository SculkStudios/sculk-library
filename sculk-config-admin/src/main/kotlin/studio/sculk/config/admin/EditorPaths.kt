package studio.sculk.config.admin

import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigFile

/**
 * The editor's reading of the paths [studio.sculk.config.ConfigEdit] documents: keys joined by `.`, list indices in
 * brackets, and keys other than letters, digits, `-` and `_` in quotes with `\"` and `\\` escaped.
 */
internal object EditorPaths {
    /** The path of [key], written as [studio.sculk.config.ConfigFile.keysOf] writes it, inside the section at [parent]. */
    fun child(parent: String, key: String): String = if (parent.isEmpty()) key else "$parent.$key"

    /** Whether [path] is [outer] or lies inside it. */
    fun within(path: String, outer: String): Boolean =
        outer.isEmpty() || path == outer || path.startsWith("$outer.") || path.startsWith("$outer[")

    /** Whether [path] lies inside the section, list or map at [outer], which is not [path] itself; any path is inside the file. */
    fun inside(path: String, outer: String): Boolean = path != outer && within(path, outer)

    /** [path] and every path it lies inside, the innermost first, without the empty one that is the whole file. */
    fun enclosing(path: String): List<String> {
        val ends = mutableListOf(path.length)
        var quoted = false
        var at = 0
        while (at < path.length) {
            when (path[at]) {
                '\\' -> if (quoted) at++
                '"' -> quoted = !quoted
                '.', '[' -> if (!quoted && at > 0) ends += at
            }
            at++
        }
        return ends.sortedDescending().map { path.substring(0, it) }
    }

    /**
     * Whether a path has something in [file], read when first asked and once: a setting, a section, a list, a map or an
     * entry of one.
     */
    @OptIn(SculkExperimental::class)
    fun existing(file: ConfigFile<*>): (String) -> Boolean {
        val paths by lazy {
            val ends = file.fields().map { it.path } + file.collections().flatMap { it.entries + it.path }
            ends.flatMapTo(HashSet()) { enclosing(it) } + ""
        }
        return { it in paths }
    }

    /** Each step of [path] as an operator reads it: a key as written, unquoted, and a list index counted from one, `#3`. */
    fun labels(path: String): List<String> {
        val labels = mutableListOf<String>()
        var at = 0
        while (at < path.length) {
            when (path[at]) {
                '.' -> at++

                '[' -> {
                    val end = path.indexOf(']', at).let { if (it < 0) path.length else it }
                    labels += path.substring(at + 1, end).toIntOrNull()?.let { "#${it + 1}" } ?: path.substring(at + 1, end)
                    at = end + 1
                }

                '"' -> {
                    val key = StringBuilder()
                    at++
                    while (at < path.length && path[at] != '"') {
                        if (path[at] == '\\' && at + 1 < path.length) at++
                        key.append(path[at++])
                    }
                    labels += key.toString()
                    at++
                }

                else -> {
                    val end = path.indexOfAny(charArrayOf('.', '['), at).let { if (it < 0) path.length else it }
                    labels += path.substring(at, end)
                    at = end
                }
            }
        }
        return labels
    }

    /** The last step of [path] as [labels] reads it. */
    fun label(path: String): String = labels(path).lastOrNull().orEmpty()
}
