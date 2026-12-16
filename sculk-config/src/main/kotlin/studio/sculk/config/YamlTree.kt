package studio.sculk.config

import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.StreamDataWriter
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.comments.CommentLine
import org.snakeyaml.engine.v2.comments.CommentType
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.NodeTuple
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Optional

/** Parsing, printing and merging node trees, comments included. */
internal object YamlTree {
    private val load = LoadSettings.builder().setParseComments(true).build()
    private val dump = DumpSettings.builder()
        .setDumpComments(true)
        .setDefaultFlowStyle(FlowStyle.BLOCK)
        .setIndent(2)
        .setIndicatorIndent(2)
        .setIndentWithIndicator(true)
        .setWidth(LINE_WIDTH)
        .build()

    fun parse(text: String, shared: (String, Node) -> Unit = { _, _ -> }): MappingNode {
        val root = try {
            Compose(load).composeString(text).orElse(null)
        } catch (_: ClassCastException) {
            // snakeyaml-engine 3.2 composes some comments inside flow collections by casting them to nodes, and throws.
            throw ConfigDecodingException(
                InvalidConfig(
                    "",
                    "",
                    null,
                    "valid YAML",
                    "a comment the YAML reader cannot place",
                    "Move comments out of [ ] and { } lists.",
                ),
            )
        } ?: return emptyMapping()
        // snakeyaml-engine composes a file of only comments as a comment-tagged mapping over an immutable list, and drops the
        // comments; keys are added to ours, and the comments are read back from the text so the operator's lines survive.
        if (root is MappingNode && root.tag == Tag.COMMENT) return emptyMapping().also { it.blockComments = commentsOf(text) }
        val mapping = root as? MappingNode
            ?: throw ConfigDecodingException(
                InvalidConfig("", "", root.line(), "a section of keys at the top of the file", NodeDecoder.describe(root)),
            )
        checkKeys(mapping, "", Collections.newSetFromMap(IdentityHashMap()), shared)
        return mapping
    }

    private fun checkKeys(node: Node, path: String, seen: MutableSet<Node>, shared: (String, Node) -> Unit) {
        if (!seen.add(node)) {
            if (node is MappingNode || node is SequenceNode) shared(path, node)
            return
        }
        when (node) {
            is MappingNode -> {
                val keys = mutableSetOf<String>()
                for (entry in node.value) {
                    val key = keyOf(entry) ?: continue
                    val child = ConfigPaths.key(path, key)
                    if (!keys.add(key)) {
                        throw ConfigDecodingException(
                            InvalidConfig("", child, entry.keyNode.line(), "a unique setting", "a duplicate key"),
                        )
                    }
                    checkKeys(entry.valueNode, child, seen, shared)
                }
            }

            is SequenceNode -> node.value.forEachIndexed { index, item -> checkKeys(item, ConfigPaths.index(path, index), seen, shared) }
        }
    }

    private fun commentsOf(text: String): List<CommentLine> =
        text.lines().map(String::trim).dropLastWhile(String::isEmpty).mapNotNull { line ->
            when {
                line.isEmpty() -> CommentLine(Optional.empty(), Optional.empty(), "", CommentType.BLANK_LINE)
                line.startsWith('#') -> CommentLine(Optional.empty(), Optional.empty(), line.substring(1), CommentType.BLOCK)
                else -> null
            }
        }

    fun print(node: Node): String {
        // Dump prints no comments of a mapping itself, so a file that was only comments keeps them above its first key.
        val first = (node as? MappingNode)?.value?.firstOrNull()?.keyNode
        if (first != null && !node.blockComments.isNullOrEmpty()) {
            first.blockComments = node.blockComments + first.blockComments.orEmpty()
            node.blockComments = null
        }
        val out = StringBuilder()
        Dump(dump).dumpNode(
            node,
            object : StreamDataWriter {
                override fun write(str: String) {
                    out.append(str)
                }

                override fun write(str: String, off: Int, len: Int) {
                    out.append(str, off, off + len)
                }
            },
        )
        return out.toString()
    }

    /**
     * Whether [text] parses again. The writer does not always write what the reader reads back: a key over 128 characters is
     * written as `? key`, and blank lines kept before its value then land where the value should be.
     */
    fun readable(text: String): Boolean = try {
        Compose(load).composeString(text)
        true
    } catch (_: YamlEngineException) {
        false
    } catch (_: ClassCastException) {
        false
    }

    /** Where [node] was in the tree an edit started from, as [setOrigin] noted it; null for a node an edit made. */
    fun originOf(node: Node): String? = node.getProperty(ORIGIN) as? String

    fun setOrigin(node: Node, path: String) {
        node.setProperty(ORIGIN, path)
    }

    /**
     * Notes on each node of [to] without an origin the one of the node at the same place of [from], where both are of one
     * kind. With [respelled], [to] holds the same entries with keys that may be written another way, `1` for `01`, so
     * those with no key in common are taken in order.
     */
    fun keepOrigins(from: Node, to: Node, respelled: Boolean = false) {
        if (from.nodeType != to.nodeType) return
        if (originOf(to) == null) originOf(from)?.let { setOrigin(to, it) }
        if (from is SequenceNode && to is SequenceNode) from.value.zip(to.value).forEach { (old, new) -> keepOrigins(old, new, respelled) }
        if (from is MappingNode && to is MappingNode) {
            val old = from.value.associate { keyOf(it) to it.valueNode }
            val (known, others) = to.value.partition { keyOf(it) in old }
            known.forEach { tuple -> old[keyOf(tuple)]?.let { keepOrigins(it, tuple.valueNode, respelled) } }
            val left = if (respelled) old - known.map(::keyOf).toSet() else emptyMap()
            if (left.size == others.size) left.values.zip(others).forEach { (node, tuple) -> keepOrigins(node, tuple.valueNode, true) }
        }
    }

    fun emptyMapping(): MappingNode = MappingNode(Tag.MAP, mutableListOf(), FlowStyle.BLOCK)

    fun keyOf(tuple: NodeTuple): String? = (tuple.keyNode as? ScalarNode)?.value

    fun get(mapping: MappingNode, key: String): Node? = mapping.value.firstOrNull { keyOf(it) == key }?.valueNode

    /** The node at a dotted path such as `storage.hosts[1].port`, or null. */
    fun find(root: Node, path: String): Node? {
        if (path.isEmpty()) return root
        var current: Node? = root
        for (segment in path.split('.')) {
            val name = segment.substringBefore('[')
            current = (current as? MappingNode)?.let { get(it, name) }
            INDEX.findAll(segment).forEach { match -> current = (current as? SequenceNode)?.value?.getOrNull(match.groupValues[1].toInt()) }
        }
        return current
    }

    /**
     * Adds every key [complete] has and [existing] lacks, recursing into sections both have, and
     * never touching what is already there. A map's entries are the operator's, so a map that
     * exists is never extended. [added] receives the dotted path and value of each key added.
     */
    fun fillMissing(existing: MappingNode, complete: MappingNode, prefix: String = "", added: (String, Node) -> Unit = { _, _ -> }) {
        for (tuple in complete.value) {
            val key = keyOf(tuple) ?: continue
            val present = existing.value.firstOrNull { keyOf(it) == key }?.valueNode
            val section = tuple.valueNode
            val path = if (prefix.isEmpty()) key else "$prefix.$key"
            when {
                present == null -> {
                    existing.value.add(tuple)
                    added(path, section)
                }

                present is MappingNode && section is MappingNode && !YamlEncoding.isMap(section) && sameType(present, section) ->
                    fillMissing(present, section, path, added)
            }
        }
    }

    private fun sameType(a: Node, b: Node): Boolean {
        val typeA = (a as? MappingNode)?.let { get(it, NodeDecoder.TYPE_KEY) as? ScalarNode }?.value
        val typeB = (b as? MappingNode)?.let { get(it, NodeDecoder.TYPE_KEY) as? ScalarNode }?.value
        return typeA == typeB
    }

    /**
     * Writes [generated]'s values into [existing], keeping the operator's comments, key order and
     * unknown keys. A map takes exactly [generated]'s entries, keeping the comments of those that
     * remain. A list keeps each item's comments by position. An unchanged typed value keeps the
     * original spelling, including placeholders whose resolved text the encoder would normalise.
     */
    fun merge(existing: Node, generated: Node, baseline: Node? = null, resolve: (String) -> String): Node = when {
        existing is MappingNode && generated is MappingNode && YamlEncoding.isMap(generated) -> existing.apply {
            val previous = value.toList()
            value.clear()
            generated.value.mapTo(value) { entry ->
                val key = keyOf(entry)?.let(resolve)
                val kept = previous.firstOrNull { keyOf(it)?.let(resolve) == key }
                val before = (baseline as? MappingNode)?.value?.firstOrNull { keyOf(it)?.let(resolve) == key }?.valueNode
                if (kept == null) entry else NodeTuple(kept.keyNode, merge(kept.valueNode, entry.valueNode, before, resolve))
            }
        }

        existing is MappingNode && generated is MappingNode -> existing.apply {
            for (tuple in generated.value) {
                val key = keyOf(tuple) ?: continue
                val index = value.indexOfFirst { keyOf(it) == key }
                if (index < 0) {
                    value.add(tuple)
                } else {
                    val before = (baseline as? MappingNode)?.let { get(it, key) }
                    value[index] = NodeTuple(value[index].keyNode, merge(value[index].valueNode, tuple.valueNode, before, resolve))
                }
            }
        }

        existing is SequenceNode && generated is SequenceNode -> SequenceNode(
            generated.tag,
            generated.value.mapIndexed { index, item ->
                val before = (baseline as? SequenceNode)?.value?.getOrNull(index)
                existing.value.getOrNull(index)?.let { merge(it, item, before, resolve) } ?: item
            },
            generated.flowStyle,
        ).also { copyComments(existing, it) }

        existing is ScalarNode &&
            generated is ScalarNode &&
            baseline is ScalarNode &&
            baseline.tag == generated.tag && baseline.value == generated.value -> existing

        existing is ScalarNode &&
            generated is ScalarNode &&
            baseline == null &&
            Sections.read(existing, resolve) == Sections.read(generated, resolve) -> existing

        else -> generated.also { copyComments(existing, it) }
    }

    fun copyComments(from: Node, to: Node) {
        to.blockComments = from.blockComments
        to.inLineComments = from.inLineComments
        to.endComments = from.endComments
    }

    /** A copy of [node] that shares nothing with it, comments and origins included, so editing one never changes the other. */
    fun copy(node: Node): Node = when (node) {
        is ScalarNode -> ScalarNode(node.tag, node.value, node.scalarStyle)

        is SequenceNode -> SequenceNode(node.tag, node.value.mapTo(ArrayList(), ::copy), node.flowStyle)

        is MappingNode -> {
            val tuples = node.value.mapTo(ArrayList()) { NodeTuple(copy(it.keyNode), copy(it.valueNode)) }
            if (YamlEncoding.isMap(node)) YamlEncoding.map(tuples) else MappingNode(node.tag, tuples, node.flowStyle)
        }

        else -> node
    }.also { copy ->
        copyComments(node, copy)
        originOf(node)?.let { setOrigin(copy, it) }
    }

    /** The value [step] reaches from [node]: a key of a mapping, matched as [resolve] reads it, or an index of a sequence. */
    fun child(node: Node?, step: Step, resolve: (String) -> String): Node? = when {
        node is MappingNode && step is Step.Key -> node.value.firstOrNull { keyOf(it)?.let(resolve) == step.name }?.valueNode
        node is SequenceNode && step is Step.Index -> node.value.getOrNull(step.index)
        else -> null
    }

    /** The node [steps] reach from [root], or null when one of them reaches nothing. */
    fun at(root: Node, steps: List<Step>, resolve: (String) -> String): Node? =
        steps.fold<Step, Node?>(root) { node, step -> child(node, step, resolve) }

    /**
     * Moves the value at [from] to [to], creating sections on the way. Returns false, changing
     * nothing, when [from] does not exist or a parent of [to] is not a section.
     */
    fun move(root: MappingNode, from: String, to: String): Boolean {
        if (find(root, from) == null) return false
        val (parent, key) = parentOf(root, to, create = true) ?: return false
        val tuple = detach(root, from) ?: return false
        parent.value.removeIf { keyOf(it) == key }
        parent.value.add(
            NodeTuple(
                ScalarNode(Tag.STR, key, (tuple.keyNode as ScalarNode).scalarStyle).also {
                    copyComments(tuple.keyNode, it)
                },
                tuple.valueNode,
            ),
        )
        pruneEmptySections(root, from)
        return true
    }

    fun remove(root: MappingNode, path: String): Boolean {
        if (detach(root, path) == null) return false
        pruneEmptySections(root, path)
        return true
    }

    /** Removes the sections on the way to [path] that a move or removal left empty, deepest first, so none is left as `{}`. */
    private fun pruneEmptySections(root: MappingNode, path: String) {
        val sections = path.split('.').dropLast(1)
        for (depth in sections.size downTo 1) {
            val holder = find(root, sections.take(depth - 1).joinToString(".")) as? MappingNode ?: return
            val section = get(holder, sections[depth - 1]) as? MappingNode ?: return
            if (section.value.isNotEmpty()) return
            holder.value.removeIf { keyOf(it) == sections[depth - 1] }
        }
    }

    /**
     * Replaces the value at [path] with [change] of its plain values, merged into the old node so the comments of what
     * remains survive. Returns whether the value changed; false, changing nothing, when [path] is absent.
     */
    fun transform(root: MappingNode, path: String, migration: Int, change: (Any?) -> Any?): Boolean {
        val (parent, key) = parentOf(root, path, create = false) ?: return false
        val index = parent.value.indexOfFirst { keyOf(it) == key }
        if (index < 0) return false
        return transform(PatternMatch(parent, index, path), migration, change)
    }

    /** As [transform] by path, for the value [match] reached: an entry of a section or an item of a list. */
    fun transform(match: PatternMatch, migration: Int, change: (Any?) -> Any?): Boolean {
        val holder = match.holder
        val node = when (holder) {
            is MappingNode -> holder.value[match.index].valueNode
            is SequenceNode -> holder.value[match.index]
            else -> return false
        }
        val before = try {
            Sections.read(node) { it }
        } catch (_: IllegalArgumentException) {
            throw ConfigDecodingException(untransformable(match.path, node, migration))
        }
        val after = try {
            change(before)
        } catch (_: RuntimeException) {
            // The exception's message may quote the value, which may be a secret; only the value's shape is reported.
            throw ConfigDecodingException(untransformable(match.path, node, migration))
        }
        if (after == before) return false
        val merged = merge(node, Sections.write(after, text = { it })) { it }
        when (holder) {
            is MappingNode -> holder.value[match.index] = NodeTuple(holder.value[match.index].keyNode, merged)
            is SequenceNode -> holder.value[match.index] = merged
        }
        return true
    }

    private fun untransformable(path: String, node: Node, migration: Int) = InvalidConfig(
        "",
        path,
        node.line(),
        "a value the upgrade from version $migration can convert",
        when (node) {
            is MappingNode -> "a section it cannot"
            is SequenceNode -> "a list it cannot"
            else -> "a value it cannot"
        },
        "Correct the value by hand, or remove the key to have it generated again.",
    )

    fun set(root: MappingNode, path: String, value: Node) {
        val (parent, key) = checkNotNull(parentOf(root, path, create = true)) { "Cannot set $path: a parent is not a section." }
        val index = parent.value.indexOfFirst { keyOf(it) == key }
        val tuple = NodeTuple(YamlEncoding.scalar(key), value)
        if (index < 0) parent.value.add(tuple) else parent.value[index] = NodeTuple(parent.value[index].keyNode, value)
    }

    private fun detach(root: MappingNode, path: String): NodeTuple? {
        val (parent, key) = parentOf(root, path, create = false) ?: return null
        val index = parent.value.indexOfFirst { keyOf(it) == key }
        if (index < 0) return null
        val tuple = parent.value.removeAt(index)
        if (parent === root && index == 0) keepHeader(root, tuple.keyNode)
        return tuple
    }

    // The comments above a file's first key, up to their last blank line, are the file's header: they stay at the top.
    private fun keepHeader(root: MappingNode, first: Node) {
        val comments = first.blockComments.orEmpty()
        val end = comments.indexOfLast { it.commentType == CommentType.BLANK_LINE }
        if (end < 0) return
        first.blockComments = comments.drop(end + 1)
        val header = comments.take(end + 1)
        val holder = root.value.firstOrNull()?.keyNode ?: root
        holder.blockComments = header + holder.blockComments.orEmpty()
    }

    private fun parentOf(root: MappingNode, path: String, create: Boolean): Pair<MappingNode, String>? {
        val segments = path.split('.')
        var current = root
        for (segment in segments.dropLast(1)) {
            val next = get(current, segment)
            current = when {
                next is MappingNode -> next
                next == null && create -> emptyMapping().also { current.value.add(NodeTuple(YamlEncoding.scalar(segment), it)) }
                else -> return null
            }
        }
        return current to segments.last()
    }

    private const val LINE_WIDTH = 120
    private const val ORIGIN = "sculk.origin"
    private val INDEX = Regex("""\[(\d+)]""")
}
