package studio.sculk.config

import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.SequenceNode

/** One step of a migration's path pattern: a [ConfigPaths] step, or a wildcard over keys, items or any depth. */
internal sealed interface Pattern {
    data class Key(val name: String) : Pattern

    data class Index(val index: Int) : Pattern

    /** `*`: every key of a section or map. */
    data object AnyKey : Pattern

    /** `[*]`: every item of a list. */
    data object AnyItem : Pattern

    /** `**`: any number of keys and items, none included. */
    data object AnyDepth : Pattern
}

/** One value a pattern reached: the [index] of its entry in [holder], a section's tuple or a list's item, and its [path]. */
internal class PatternMatch(val holder: Node, val index: Int, val path: String)

/**
 * The paths a migration step addresses: [ConfigPaths] syntax, `menus.main."title text"` or `rewards[2].command`, with
 * `*` for every key of a section or map, `[*]` for every item of a list, and `**` for any depth, as in `**.icon`.
 */
internal object ConfigPatterns {
    private val PLAIN = Regex("[A-Za-z0-9_-]+")

    /** Whether [path] uses more than the plain dotted keys that migration paths have always been. */
    fun extended(path: String): Boolean = path.any { it == '*' || it == '[' || it == '"' }

    /** The steps of [path], or null when it is not a pattern: empty, starting with an index, or ending in `**`. */
    fun parse(path: String): List<Pattern>? {
        val steps = mutableListOf<Pattern>()
        var at = 0
        while (at < path.length || steps.isEmpty()) {
            if (steps.isNotEmpty()) {
                when (path[at]) {
                    '.' -> at++

                    '[' -> {
                        val end = path.indexOf(']', at)
                        if (end < 0) return null
                        val inner = path.substring(at + 1, end)
                        steps += when {
                            inner == "*" -> Pattern.AnyItem
                            inner.isNotEmpty() && inner.all(Char::isDigit) -> Pattern.Index(inner.toIntOrNull() ?: return null)
                            else -> return null
                        }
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
                    when (val char = path[at++]) {
                        '"' -> break
                        '\\' -> name.append(path.getOrNull(at++) ?: return null)
                        else -> name.append(char)
                    }
                }
                steps += Pattern.Key(name.toString())
            } else {
                val end = path.indexOfAny(charArrayOf('.', '['), at).let { if (it < 0) path.length else it }
                steps += when (val name = path.substring(at, end)) {
                    "*" -> Pattern.AnyKey
                    "**" -> Pattern.AnyDepth
                    else -> if (PLAIN.matches(name)) Pattern.Key(name) else return null
                }
                at = end
            }
        }
        return steps.takeUnless { it.last() == Pattern.AnyDepth }
    }

    /** Every value under [root] that [steps] reach, each once, a value before the values inside it. */
    fun find(root: MappingNode, steps: List<Pattern>): List<PatternMatch> = buildList { descend(root, steps, "", this) }

    private fun descend(node: Node, steps: List<Pattern>, path: String, out: MutableList<PatternMatch>) {
        val step = steps.first()
        val rest = steps.drop(1)
        fun reach(index: Int, child: Node, childPath: String) {
            if (rest.isEmpty()) out += PatternMatch(node, index, childPath) else descend(child, rest, childPath, out)
        }
        when (step) {
            is Pattern.Key -> if (node is MappingNode) {
                val index = node.value.indexOfFirst { YamlTree.keyOf(it) == step.name }
                if (index >= 0) reach(index, node.value[index].valueNode, ConfigPaths.key(path, step.name))
            }

            Pattern.AnyKey -> if (node is MappingNode) {
                node.value.forEachIndexed { index, tuple ->
                    val key = YamlTree.keyOf(tuple) ?: return@forEachIndexed
                    reach(index, tuple.valueNode, ConfigPaths.key(path, key))
                }
            }

            is Pattern.Index -> if (node is SequenceNode && step.index < node.value.size) {
                reach(step.index, node.value[step.index], ConfigPaths.index(path, step.index))
            }

            Pattern.AnyItem -> if (node is SequenceNode) {
                node.value.forEachIndexed { index, item -> reach(index, item, ConfigPaths.index(path, index)) }
            }

            // Zero steps first, then one more step of any kind with `**` still ahead, so each path is reached once.
            Pattern.AnyDepth -> {
                descend(node, rest, path, out)
                when (node) {
                    is MappingNode -> node.value.forEach { tuple ->
                        val key = YamlTree.keyOf(tuple) ?: return@forEach
                        descend(tuple.valueNode, steps, ConfigPaths.key(path, key), out)
                    }

                    is SequenceNode -> node.value.forEachIndexed { index, item ->
                        descend(item, steps, ConfigPaths.index(path, index), out)
                    }

                    else -> Unit
                }
            }
        }
    }
}
