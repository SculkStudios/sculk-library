package studio.sculk.config

/** One step of a setting's path: a key of a section or a map, or an index of a list. */
internal sealed interface Step {
    data class Key(val name: String) : Step

    data class Index(val index: Int) : Step
}

/**
 * The paths [ConfigField], [ConfigCollection] and [ConfigEdit] address settings by: keys joined by `.`, list indices in
 * brackets, as in `wheel-rewards[2].weight`. A key of letters, digits, `-` and `_` is written plain; any other is
 * quoted, with `\"` and `\\` inside the quotes, as in `enchantments."minecraft:sharpness"`. Any key may be quoted.
 */
internal object ConfigPaths {
    private val PLAIN = Regex("[A-Za-z0-9_-]+")

    fun key(parent: String, key: String): String = if (parent.isEmpty()) quote(key) else "$parent.${quote(key)}"

    fun index(parent: String, index: Int): String = "$parent[$index]"

    fun quote(key: String): String = if (PLAIN.matches(key)) key else "\"" + key.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    fun format(steps: List<Step>): String = steps.fold("") { path, step ->
        when (step) {
            is Step.Key -> key(path, step.name)
            is Step.Index -> index(path, step.index)
        }
    }

    /** The steps of [path], or null when it is not a path: empty, starting with an index, or with an unclosed quote. */
    fun parse(path: String): List<Step>? {
        val steps = mutableListOf<Step>()
        var at = 0
        while (at < path.length || steps.isEmpty()) {
            if (steps.isNotEmpty()) {
                when (path[at]) {
                    '.' -> at++

                    '[' -> {
                        val end = path.indexOf(']', at)
                        if (end < 0) return null
                        val digits = path.substring(at + 1, end)
                        if (digits.isEmpty() || !digits.all(Char::isDigit)) return null
                        steps += Step.Index(digits.toIntOrNull() ?: return null)
                        at = end + 1
                        continue
                    }

                    else -> return null
                }
            }
            if (at >= path.length) return null
            if (path[at] == '"') {
                val name = StringBuilder()
                at++
                while (true) {
                    if (at >= path.length) return null
                    val char = path[at++]
                    when (char) {
                        '"' -> break
                        '\\' -> name.append(path.getOrNull(at++) ?: return null)
                        else -> name.append(char)
                    }
                }
                steps += Step.Key(name.toString())
            } else {
                val end = path.indexOfAny(charArrayOf('.', '['), at).let { if (it < 0) path.length else it }
                val name = path.substring(at, end)
                if (!PLAIN.matches(name)) return null
                steps += Step.Key(name)
                at = end
            }
        }
        return steps
    }
}
