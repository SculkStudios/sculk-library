@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.modules.SerializersModule
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.NodeTuple
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigCollection.Shape

/**
 * Applies [ConfigEdit]s, in order, to [tree], the encoded value being edited, checking each against the type, and in
 * step to [raw], the file's own tree when a preview needs its placeholders. [defaults] decodes a tree without its
 * annotations' checks and encodes it again, which fills a new entry with its class's defaults. Failures throw
 * [ConfigDecodingException].
 */
internal class ConfigEditing(
    private val file: String,
    private val root: Slot,
    private val module: SerializersModule,
    private val resolve: (String) -> String,
    val tree: MappingNode,
    val raw: MappingNode?,
    private val defaults: (MappingNode) -> MappingNode,
) {
    private val structural = mutableListOf<TreeEdit>()

    /**
     * Applies every edit made so far that adds, copies, removes or renames an entry, or moves one in a list, to [file],
     * the file's tree, so the merge that follows finds each entry's comments, and a copy its placeholders, where the
     * entry now is. Values are left to the merge.
     */
    fun replay(file: MappingNode) = structural.forEach { it.apply(file, resolve) }

    fun apply(edit: ConfigEdit) {
        when (edit) {
            is ConfigEdit.Set -> set(edit)
            is ConfigEdit.Insert -> insert(edit)
            is ConfigEdit.Copy -> copy(edit)
            is ConfigEdit.Replace<*> -> replace(edit)
            is ConfigEdit.Remove -> remove(edit)
            is ConfigEdit.Move -> move(edit)
            is ConfigEdit.Rename -> rename(edit)
            is ConfigEdit.Clear -> clear(edit)
            is ConfigEdit.Unchanged -> unchanged(edit)
        }
    }

    private class Place(val steps: List<Step>, val slot: Slot, val node: Node?) {
        val path: String get() = ConfigPaths.format(steps)
    }

    private fun set(edit: ConfigEdit.Set) {
        val place = place(edit.path)
        if (place.slot.shape != Shape.VALUE) unknown(edit.path)
        if (place.node == null) missing(place.steps)
        // Security boundary: edited text comes from players, so a placeholder in it must never read the environment.
        run(TreeEdit.Replace(place.steps, valueNode(place.slot, edit.value)))
    }

    private fun <E> replace(edit: ConfigEdit.Replace<E>) {
        val place = place(edit.path)
        if (place.node == null) missing(place.steps)
        val given = ConfigSchema.slot(edit.serializer.descriptor, emptyList(), module)
        if (!place.slot.sameType(given, module)) {
            fail(edit.path, "a value of ${place.slot.descriptor.serialName.removeSuffix("?")}", "one of ${given.descriptor.serialName}")
        }
        if (edit.value == null && !place.slot.nullable) fail(edit.path, "a value", "null")
        // The encoder escapes text, so a placeholder in a value built from a player's item never reads the environment.
        run(TreeEdit.Replace(place.steps, YamlEncoding.encode(edit.serializer, edit.value, module)))
    }

    private fun insert(edit: ConfigEdit.Insert) = insert(edit.path) { place, slot, placing ->
        placing(built(place, slot, entry(place, slot, edit.value), placing))
    }

    private fun copy(edit: ConfigEdit.Copy) {
        val source = place(edit.from)
        if (source.node == null) missing(source.steps)
        insert(edit.path) { place, slot, placing ->
            if (!slot.sameType(source.slot, module)) fail(place.path, "a copy of an entry like those it holds", "a copy of ${edit.from}")
            // Security boundary: each tree copies its own node, so the file's copy keeps its placeholders, never their values.
            TreeEdit.CopyAt(source.steps, placing)
        }
    }

    /**
     * Adds an entry at [path], an index of a list, a new key of a map, or a section that is null, by the edit [make]
     * returns, given the edit that places a node there.
     */
    private fun insert(path: String, make: (Place, Slot, placing: (Node) -> TreeEdit) -> TreeEdit) {
        val steps = steps(path)
        val last = steps.last()
        val holder = container(steps.dropLast(1), path)
        val slot = ConfigSchema.child(holder.slot, last, module) ?: unknown(path)
        val place = Place(steps, slot, YamlTree.child(holder.node, last, resolve))
        when (holder.slot.shape) {
            Shape.LIST -> {
                val sequence = filled(holder) as SequenceNode
                val index = (last as Step.Index).index
                if (index > sequence.value.size) stale(place, "an index from 0 to ${sequence.value.size}", "index $index")
                run(make(place, slot) { TreeEdit.InsertAt(holder.steps, index, it) })
            }

            Shape.MAP -> {
                filled(holder)
                val key = (last as Step.Key).name
                if (place.node != null) fail(path, "a key ${holder.path} does not have yet", "'$key', which it has")
                run(make(place, slot) { TreeEdit.PutKey(holder.steps, key, it) })
            }

            else -> {
                if (slot.shape != Shape.SECTION || !slot.nullable) {
                    fail(path, "an index of a list, a new key of a map, or a section that may be null", "'$path'")
                }
                if (place.node != null && !NodeDecoder.isNull(place.node)) {
                    fail(path, "a section that is not set", "one that is", "Set its settings instead.")
                }
                run(make(place, slot) { TreeEdit.Replace(steps, it, structural = true) })
            }
        }
    }

    /** [node] filled with its class's defaults when it is a section, as it is once [placing] places it. */
    private fun built(place: Place, slot: Slot, node: Node, placing: (Node) -> TreeEdit): Node {
        if (slot.shape != Shape.SECTION || node !is MappingNode) return node
        val scratch = YamlTree.copy(tree) as MappingNode
        placing(node).apply(scratch, resolve)
        return YamlTree.at(defaults(scratch), place.steps, resolve) ?: node
    }

    private fun entry(place: Place, slot: Slot, value: String?): Node {
        if (value != null && slot.shape != Shape.VALUE) {
            fail(
                place.path,
                "an entry made from its defaults",
                "a value for a new ${shapeName(slot)}",
                "Insert it without one, then set it.",
            )
        }
        return when (slot.shape) {
            Shape.VALUE -> value?.let { valueNode(slot, it) } ?: zero(slot)
            Shape.LIST -> SequenceNode(Tag.SEQ, ArrayList(), FlowStyle.BLOCK)
            Shape.MAP -> YamlEncoding.map(ArrayList())
            Shape.SECTION -> required(slot)
            null -> unknown(place.path)
        }
    }

    private fun remove(edit: ConfigEdit.Remove) {
        val (holder, place) = entryOf(edit.path, "Clear it to leave it empty.")
        when (val last = place.steps.last()) {
            is Step.Index -> run(TreeEdit.RemoveAt(holder.steps, last.index))
            is Step.Key -> run(TreeEdit.RemoveKey(holder.steps, last.name))
        }
    }

    private fun move(edit: ConfigEdit.Move) {
        val (holder, place) = entryOf(edit.path, null)
        val size = sizeOf(holder.node)
        if (edit.to !in 0 until size) stale(place, "a position from 0 to ${size - 1}", "position ${edit.to}")
        when (val last = place.steps.last()) {
            is Step.Index -> run(TreeEdit.MoveAt(holder.steps, last.index, edit.to))
            is Step.Key -> run(TreeEdit.MoveKey(holder.steps, last.name, edit.to))
        }
    }

    private fun rename(edit: ConfigEdit.Rename) {
        val (holder, place) = entryOf(edit.path, null)
        val from = (place.steps.last() as? Step.Key)?.name
        if (holder.slot.shape != Shape.MAP || from == null) fail(edit.path, "an entry of a map", "an entry of a list")
        if (edit.key == from) return
        if (YamlTree.child(holder.node, Step.Key(edit.key), resolve) != null) {
            fail(ConfigPaths.key(holder.path, edit.key), "a key ${holder.path} does not have yet", "'${edit.key}', which it has")
        }
        run(TreeEdit.RenameKey(holder.steps, from, edit.key))
    }

    private fun clear(edit: ConfigEdit.Clear) {
        val place = place(edit.path)
        if (place.node == null) missing(place.steps)
        if (!place.slot.nullable) fail(edit.path, "a setting that may be empty", "one that must be set")
        run(TreeEdit.Replace(place.steps, YamlEncoding.scalar("null", Tag.NULL)))
    }

    private fun unchanged(edit: ConfigEdit.Unchanged) {
        val place = place(edit.path)
        val now = ConfigLayouts(module, resolve, collect = false).fingerprint(place.slot, place.path, place.node)
        if (now != edit.fingerprint) {
            fail(
                edit.path,
                "${edit.path} as it was when it was read",
                "entries another change has added, removed, moved or edited since",
                "Open it again and redo the change.",
            )
        }
    }

    /** The holder of the entry at [path], a list or a map, and the entry, which must exist. */
    private fun entryOf(path: String, sectionHint: String?): Pair<Place, Place> {
        val steps = steps(path)
        val holder = container(steps.dropLast(1), path)
        val slot = ConfigSchema.child(holder.slot, steps.last(), module) ?: unknown(path)
        if (holder.slot.shape != Shape.LIST && holder.slot.shape != Shape.MAP) {
            fail(path, "an entry of a list or a map", "a setting", sectionHint.takeIf { slot.nullable && slot.shape == Shape.SECTION })
        }
        val node = YamlTree.child(holder.node, steps.last(), resolve) ?: missing(steps)
        return holder to Place(steps, slot, node)
    }

    /** The list, map or section holding an entry of [entry]; it must exist, though it may be null. */
    private fun container(steps: List<Step>, entry: String): Place {
        if (steps.isEmpty()) return Place(steps, root, tree)
        val holder = place(steps, entry)
        if (holder.node == null) missing(holder.steps)
        return holder
    }

    /** A null list or map at [holder] made empty, so an entry can be added to it. */
    private fun filled(holder: Place): Node {
        val node = checkNotNull(holder.node) { "${holder.path} was checked to exist." }
        if (!NodeDecoder.isNull(node)) return node
        val empty = if (holder.slot.shape ==
            Shape.LIST
        ) {
            SequenceNode(Tag.SEQ, ArrayList(), FlowStyle.BLOCK)
        } else {
            YamlEncoding.map(ArrayList())
        }
        run(TreeEdit.Replace(holder.steps, empty, structural = true))
        return checkNotNull(YamlTree.at(tree, holder.steps, resolve)) { "${holder.path} was just set." }
    }

    private fun place(path: String): Place = place(steps(path), path)

    /** Where [steps] lead, which every step but the last must reach; the last may reach nothing, a missing entry. */
    private fun place(steps: List<Step>, path: String): Place {
        var slot = root
        var node: Node? = tree
        steps.forEachIndexed { index, step ->
            slot = ConfigSchema.child(slot, step, module) ?: unknown(path)
            val holder = node
            if (holder == null) missing(steps.take(index))
            if (NodeDecoder.isNull(holder)) {
                val empty = ConfigPaths.format(steps.take(index))
                fail(empty, "a value at $empty", "null", "Add it first with an insert.")
            }
            node = YamlTree.child(holder, step, resolve)
        }
        return Place(steps, slot, node)
    }

    private fun steps(path: String): List<Step> = ConfigPaths.parse(path) ?: unknown(path)

    private fun valueNode(slot: Slot, value: String): ScalarNode {
        val escaped = Placeholders.escape(value)
        // A text setting that cannot be null is always text, so empty text or `null` stays text instead of clearing it.
        return if (slot.kind == ConfigField.Kind.TEXT && !slot.nullable) YamlEncoding.text(escaped) else YamlEncoding.scalar(escaped)
    }

    /** The empty value of a single value: null where it may be, else empty text, the bottom of its range, false or its first choice. */
    private fun zero(slot: Slot): Node {
        if (slot.nullable) return YamlEncoding.scalar("null", Tag.NULL)
        val zero = slot.range?.let { 0.0.coerceIn(it.start, it.endInclusive) } ?: 0.0
        return when (slot.kind) {
            ConfigField.Kind.WHOLE -> YamlEncoding.scalar(zero.toLong().toString(), Tag.INT)
            ConfigField.Kind.DECIMAL -> YamlEncoding.scalar(zero.toString(), Tag.FLOAT)
            ConfigField.Kind.TOGGLE -> YamlEncoding.scalar("false", Tag.BOOL)
            ConfigField.Kind.CHOICE -> YamlEncoding.text(slot.choices.firstOrNull().orEmpty())
            else -> YamlEncoding.text("")
        }
    }

    /** A section holding an empty value for each property that has no default; the decoder supplies the rest. */
    private fun required(slot: Slot): MappingNode {
        val tuples = ArrayList<NodeTuple>()
        for ((key, child) in ConfigSchema.elements(slot, module)) {
            if (!ConfigSchema.required(slot, key)) continue
            val node = when (child.shape) {
                Shape.VALUE -> zero(child)
                Shape.LIST -> SequenceNode(Tag.SEQ, ArrayList(), FlowStyle.BLOCK)
                Shape.MAP -> YamlEncoding.map(ArrayList())
                Shape.SECTION -> if (child.nullable) YamlEncoding.scalar("null", Tag.NULL) else required(child)
                null -> continue
            }
            tuples += NodeTuple(YamlEncoding.scalar(key), node)
        }
        return MappingNode(Tag.MAP, tuples, FlowStyle.BLOCK)
    }

    private fun sizeOf(node: Node?): Int = when (node) {
        is SequenceNode -> node.value.size
        is MappingNode -> node.value.size
        else -> 0
    }

    private fun run(edit: TreeEdit) {
        edit.apply(tree, resolve)
        raw?.let { edit.apply(it, resolve) }
        if (edit.structural) structural += edit
    }

    private fun shapeName(slot: Slot): String = slot.shape?.name?.lowercase() ?: "value"

    private fun fail(path: String, expected: String, received: String, hint: String? = null): Nothing =
        throw ConfigDecodingException(InvalidConfig(file, path, null, expected, received, hint))

    private fun unknown(path: String): Nothing = fail(path, "a setting of this configuration", path)

    private fun missing(steps: List<Step>): Nothing {
        val holder = ConfigPaths.format(steps.dropLast(1))
        val node = YamlTree.at(tree, steps.dropLast(1), resolve)
        val path = ConfigPaths.format(steps)
        when (val last = steps.last()) {
            is Step.Index -> fail(path, "an entry of $holder, which has ${sizeOf(node)}", "none at index ${last.index}", STALE)
            is Step.Key -> fail(path, "a key of $holder", "no entry '${last.name}'", STALE)
        }
    }

    private fun stale(place: Place, expected: String, received: String): Nothing = fail(place.path, expected, received, STALE)

    private companion object {
        const val STALE = "Another change may have added, removed or renamed entries; read them again."
    }
}

/** One change to a node tree, addressed by steps so it applies to the encoded value and to the file's own tree alike. */
internal sealed interface TreeEdit {
    /** Whether it moves entries, so the file's tree must take it before a merge, which matches list entries by position. */
    val structural: Boolean

    /** Applies it to [root]; a tree that has nothing at its steps, as a file can, is left as it is. */
    fun apply(root: MappingNode, resolve: (String) -> String)

    /** Puts [node] at [at]; [structural] when it gives a list, map or section that is null something to add entries to. */
    class Replace(private val at: List<Step>, private val node: Node, override val structural: Boolean = false) : TreeEdit {
        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val holder = YamlTree.at(root, at.dropLast(1), resolve)
            val step = at.last()
            when {
                holder is MappingNode && step is Step.Key -> {
                    val index = holder.value.indexOfFirst { YamlTree.keyOf(it)?.let(resolve) == step.name }
                    if (index < 0) return
                    val old = holder.value[index]
                    holder.value[index] = NodeTuple(old.keyNode, YamlTree.copy(node).also { YamlTree.copyComments(old.valueNode, it) })
                }

                holder is SequenceNode && step is Step.Index -> {
                    val old = holder.value.getOrNull(step.index) ?: return
                    holder.value[step.index] = YamlTree.copy(node).also { YamlTree.copyComments(old, it) }
                }
            }
        }
    }

    class InsertAt(private val list: List<Step>, private val index: Int, private val node: Node) : TreeEdit {
        override val structural: Boolean get() = true

        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val sequence = YamlTree.at(root, list, resolve) as? SequenceNode ?: return
            if (index <= sequence.value.size) sequence.value.add(index, YamlTree.copy(node))
        }
    }

    class RemoveAt(private val list: List<Step>, private val index: Int) : TreeEdit {
        override val structural: Boolean get() = true

        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val sequence = YamlTree.at(root, list, resolve) as? SequenceNode ?: return
            if (index < sequence.value.size) sequence.value.removeAt(index)
        }
    }

    class MoveAt(private val list: List<Step>, private val from: Int, private val to: Int) : TreeEdit {
        override val structural: Boolean get() = true

        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val sequence = YamlTree.at(root, list, resolve) as? SequenceNode ?: return
            if (from < sequence.value.size && to < sequence.value.size) sequence.value.add(to, sequence.value.removeAt(from))
        }
    }

    // In the file too, so a copy made under a new key, or under a key removed and added again, finds its holder there.
    class PutKey(private val map: List<Step>, private val key: String, private val node: Node) : TreeEdit {
        override val structural: Boolean get() = true

        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val mapping = YamlTree.at(root, map, resolve) as? MappingNode ?: return
            mapping.value.add(NodeTuple(YamlEncoding.text(Placeholders.escape(key)), YamlTree.copy(node)))
        }
    }

    class RemoveKey(private val map: List<Step>, private val key: String) : TreeEdit {
        override val structural: Boolean get() = true

        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val mapping = YamlTree.at(root, map, resolve) as? MappingNode ?: return
            mapping.value.removeIf { YamlTree.keyOf(it)?.let(resolve) == key }
        }
    }

    // A map's order comes from the encoded value when merged, so a move need not reach the file first.
    class MoveKey(private val map: List<Step>, private val key: String, private val to: Int) : TreeEdit {
        override val structural: Boolean get() = false

        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val mapping = YamlTree.at(root, map, resolve) as? MappingNode ?: return
            val from = mapping.value.indexOfFirst { YamlTree.keyOf(it)?.let(resolve) == key }
            if (from >= 0 && to < mapping.value.size) mapping.value.add(to, mapping.value.removeAt(from))
        }
    }

    /** Places a copy of the node at [from] in the tree it is applied to with [placing]; a tree without one is left as it is. */
    class CopyAt(private val from: List<Step>, private val placing: (Node) -> TreeEdit) : TreeEdit {
        override val structural: Boolean get() = true

        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val node = YamlTree.at(root, from, resolve) ?: return
            placing(node).apply(root, resolve)
        }
    }

    // Renamed in the file too, so the merge, which matches a map's entries by key, keeps the entry's comments.
    class RenameKey(private val map: List<Step>, private val from: String, private val to: String) : TreeEdit {
        override val structural: Boolean get() = true

        override fun apply(root: MappingNode, resolve: (String) -> String) {
            val mapping = YamlTree.at(root, map, resolve) as? MappingNode ?: return
            val index = mapping.value.indexOfFirst { YamlTree.keyOf(it)?.let(resolve) == from }
            if (index < 0) return
            val old = mapping.value[index]
            val key = YamlEncoding.text(Placeholders.escape(to)).also { YamlTree.copyComments(old.keyNode, it) }
            mapping.value[index] = NodeTuple(key, old.valueNode)
        }
    }
}
