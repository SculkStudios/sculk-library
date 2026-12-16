package studio.sculk.doctor

import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.events.AliasEvent
import org.snakeyaml.engine.v2.events.CollectionEndEvent
import org.snakeyaml.engine.v2.events.CollectionStartEvent
import org.snakeyaml.engine.v2.events.DocumentStartEvent
import org.snakeyaml.engine.v2.events.Event
import org.snakeyaml.engine.v2.events.MappingStartEvent
import org.snakeyaml.engine.v2.events.NodeEvent
import org.snakeyaml.engine.v2.events.ScalarEvent
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import studio.sculk.Secret
import studio.sculk.failure.CredentialMask
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap

/**
 * Masks by key in a YAML document, at the positions a YAML reader reports, so quotes, comments, anchors and indentation
 * mean what they mean to the plugin that reads the file. Everything outside a secret stays as written.
 */
internal class YamlValues(private val keys: SecretKeys, private val credentials: CredentialMask) {
    private val lines = YamlLines(keys)

    // Text inside a value stands at no path of the document.
    private val embeddedLines = YamlLines(keys.withoutPaths())

    /** [text] with its secrets masked, or null when it is not YAML or nested deeper than any file a person writes. */
    fun mask(text: String): String? {
        val roots = try {
            read(text)
        } catch (_: YamlEngineException) {
            return null
        } catch (_: NumberFormatException) {
            return null
        }
        return roots?.let { Masking(text).apply { it.forEach(::walk) }.result() }
    }

    private class Node(val kind: Kind, val start: Int, var end: Int, val value: String?, parent: Node?, isFlow: Boolean) {
        /** The outermost `{ … }` or `[ … ]` this node is part of. */
        val flow: Node? = parent?.flow ?: if (isFlow) this else null

        /** For a mapping, its keys and values in turn. */
        val children = ArrayList<Node>()
        var target: Node? = null
    }

    private enum class Kind { SCALAR, SEQUENCE, MAPPING, ALIAS }

    private fun read(text: String): List<Node>? {
        val offsets = Offsets(text)
        val roots = ArrayList<Node>()
        val open = ArrayList<Node>()
        val anchors = HashMap<String, Node>()
        for (event in Parse(SETTINGS).parseString(text)) {
            if (event is DocumentStartEvent) anchors.clear()
            if (event is CollectionEndEvent) {
                val node = open.removeLast()
                // The end of a block is reported where the next value starts, so its last child knows better.
                node.end = if (node.flow != null) offsets.end(event) else node.children.lastOrNull()?.end ?: node.start
            }
            if (event !is NodeEvent) continue
            // The reader takes quadratic time on nesting.
            if (open.size > MAX_DEPTH) return null
            val parent = open.lastOrNull()
            val node = when (event) {
                is AliasEvent -> Node(Kind.ALIAS, offsets.start(event), offsets.end(event), null, parent, isFlow = false)
                    .apply { target = anchors[event.alias.value] }

                is ScalarEvent -> Node(Kind.SCALAR, offsets.start(event), offsets.end(event), event.value, parent, isFlow = false)

                else -> {
                    val kind = if (event is MappingStartEvent) Kind.MAPPING else Kind.SEQUENCE
                    val start = offsets.start(event)
                    Node(kind, start, start, null, parent, (event as CollectionStartEvent).isFlow).also { open += it }
                }
            }
            if (event !is AliasEvent) event.anchor.ifPresent { anchors[it.value] = node }
            if (parent == null) roots += node else parent.children += node
        }
        return roots
    }

    /** The reader counts code points, a string counts chars; they differ from the first emoji on. */
    private class Offsets(text: String) {
        private val chars: IntArray? = if (text.none(Char::isSurrogate)) {
            null
        } else {
            var at = 0
            IntArray(text.codePointCount(0, text.length) + 1) { point ->
                if (point > 0) at += Character.charCount(text.codePointAt(at))
                at
            }
        }

        fun start(event: Event): Int = at(event.startMark.orElseThrow().index)

        fun end(event: Event): Int = at(event.endMark.orElseThrow().index)

        private fun at(point: Int) = chars?.get(point) ?: point
    }

    private inner class Masking(private val text: String) {
        private val cuts = TreeMap<Int, Pair<Int, String>>()
        private val hidden = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        private val embedded = ArrayList<Node>()
        private var steps = 0

        /** An alias is followed with the path it stands at, so a shared section is checked everywhere it is used. */
        fun walk(root: Node) {
            val pending = ArrayDeque<Pair<Node, KeyPath?>>()
            pending += root to null
            while (pending.isNotEmpty()) {
                val (node, path) = pending.removeLast()
                // Aliases of aliases multiply without end; such a file is hidden whole.
                if (++steps > MAX_STEPS || (path != null && path.depth > MAX_DEPTH)) return cut(0, text.length, Secret.REDACTED)
                when (node.kind) {
                    Kind.SCALAR -> scalar(node, path)

                    Kind.ALIAS -> node.target?.let { pending += it to path }

                    Kind.SEQUENCE -> node.children.forEach { pending += it to path }

                    Kind.MAPPING -> for (i in 0 until node.children.size - 1 step 2) {
                        val key = node.children[i]
                        val value = node.children[i + 1]
                        val name = key.value ?: key.target?.value.orEmpty()
                        val at = if (name == MERGE) path else KeyPath(name, path)
                        if (at != null && name != MERGE && keys.matches(at)) {
                            hide(key, value)
                        } else {
                            pending += value to at
                            if (key.kind != Kind.ALIAS) pending += key to path
                        }
                    }
                }
            }
        }

        private fun scalar(node: Node, path: KeyPath?) {
            val value = node.value.orEmpty()
            val json = value.trimStart().firstOrNull().let { it == '{' || it == '[' } && JSON_KEY.containsMatchIn(value)
            val raw = text.substring(node.start, node.end)
            when {
                // `password:x` without a space is one value to the reader, and a typing error to its author.
                PAIR.find(value)?.let { keys.matches(KeyPath(it.groupValues[1], null)) } == true -> hide(node)

                json && lines.flowHolds(value, path) -> hide(node)

                // Folding and escapes keep the value pass from finding what it knows in the text as written.
                value !in raw && credentials.mask(value, listOf(CredentialMask.PRIVATE_KEY)) != value -> hide(node)

                '\n' in raw || '\r' in raw -> embedded += node
            }
        }

        private fun hide(key: Node, value: Node) {
            shared(value)
            if (key.flow != null) return cutNode(key)
            var colon = key.end
            while (colon < text.length && (text[colon].isWhitespace() || text[colon] == '#')) {
                colon = if (text[colon] == '#') lineEnd(colon) else colon + 1
            }
            // `? password` alone has no value.
            if (text.getOrNull(colon) != ':') return
            val end = maxOf(value.end, colon + 1)
            val block = value.flow == null && value.kind != Kind.SCALAR
            cut(colon + 1, rest(key.start - lineStart(key.start), trimmed(colon + 1, end), block), " " + Secret.REDACTED)
        }

        private fun hide(node: Node) {
            shared(node)
            cutNode(node)
        }

        private fun cutNode(node: Node) {
            val from = node.flow ?: node
            cut(from.start, trimmed(from.start, from.end), Secret.REDACTED)
        }

        /** Also hides what the aliases inside [secret] stand for. */
        private fun shared(secret: Node) {
            val pending = ArrayDeque(listOf(secret))
            while (pending.isNotEmpty()) {
                val node = pending.removeLast()
                if (!hidden.add(node)) continue
                pending += node.children
                node.target?.let {
                    cutNode(it)
                    pending += it
                }
            }
        }

        /** [end] without the line breaks after it, which belong to the next setting. */
        private fun trimmed(start: Int, end: Int): Int {
            var at = end
            while (at > start && text[at - 1].isWhitespace()) at--
            return at
        }

        /**
         * Where a secret ending at [end] stops: after the comment on its last line, comments indented like its content
         * and, below a [block], entries that were switched off with a `#`.
         */
        private fun rest(keyIndent: Int, end: Int, block: Boolean): Int {
            var stop = lineEnd(end)
            var line = stop
            var apart = false
            while (line < text.length) {
                val start = if (text.startsWith("\r\n", line)) line + 2 else line + 1
                line = lineEnd(start)
                val content = text.substring(start, line)
                val indent = content.indexOfFirst { !it.isWhitespace() }
                if (indent < 0) {
                    apart = true
                    continue
                }
                val entry = block && !apart && SWITCHED_OFF.containsMatchIn(content)
                if (content[indent] != '#' || (indent <= keyIndent && !entry)) break
                stop = line
            }
            return stop
        }

        private fun lineStart(at: Int): Int {
            var start = at
            while (start > 0 && text[start - 1] != '\n' && text[start - 1] != '\r') start--
            return start
        }

        private fun lineEnd(at: Int): Int {
            var end = at
            while (end < text.length && text[end] != '\n' && text[end] != '\r') end++
            return end
        }

        private fun cut(start: Int, end: Int, replacement: String) {
            val known = cuts[start]
            if (known == null || known.first < end) cuts[start] = end to replacement
        }

        fun result(): String {
            val changes = TreeMap<Int, Pair<Int, String>>()
            for ((start, cut) in cuts) {
                val last = changes.lastEntry()
                when {
                    last == null || start >= last.value.first -> changes[start] = cut
                    cut.first > last.value.first -> changes[last.key] = cut.first to last.value.second
                }
            }
            // Text of several lines, such as a help message, may hold settings of its own.
            for (node in embedded) {
                val before = changes.lowerEntry(node.end)
                if (node in hidden || (before != null && before.value.first > node.start)) continue
                val written = text.substring(node.start, node.end)
                val masked = embeddedLines.mask(written)
                if (masked != written) changes[node.start] = node.end to masked
            }
            return buildString {
                var from = 0
                for ((start, change) in changes) {
                    append(text, from, start).append(change.second)
                    from = change.first
                }
                append(text, from, text.length)
            }
        }
    }

    private companion object {
        const val MERGE = "<<"
        const val MAX_STEPS = 10_000_000
        const val MAX_DEPTH = 500
        val JSON_KEY = Regex("""[{,]\s*+"(?:\\.|[^"\\])*+"\s*+:""")
        val PAIR = Regex("""^([\w.-]++)["']?[:=](?=\S)""")
        val SWITCHED_OFF = Regex("""^\h*+#+\h*+(?:-\h|(?:"[^"]*+"|'[^']*+'|[^\s:#]++)\h*+:(?:\h|$))""")

        // The limit protects servers from input of strangers; a file here was already read and is at most Doctor.MAX_FILE_BYTES.
        val SETTINGS: LoadSettings = LoadSettings.builder().setCodePointLimit(Int.MAX_VALUE).build()
    }
}
