@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.KSerializer
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.config.ConfigCollection.Shape
import java.nio.file.Path

/**
 * A configuration with a draft of edits applied, as an editor that keeps out the settings its filter refuses may draw and
 * change it. Everything here comes from one read of the file, so what it shows, what it hands to a plugin and what it
 * says may be saved never disagree. Made by [ConfigFile.preview]; a draft that does not apply shows the file itself.
 */
@SculkInternal
public class ConfigPreview<T : Any> internal constructor(
    private val path: Path,
    private val serializer: KSerializer<T>,
    private val options: ConfigOptions<T>,
    loaded: ConfigLoader.Loaded<T>,
    edits: List<ConfigEdit>,
    private val editable: (ConfigField) -> Boolean,
) {
    /** The file's value this was read from. */
    public val value: T = loaded.value

    private val layouts = ConfigLayouts(options.module, ConfigLoader.keys(options), collect = false)
    private val editing = ConfigLoader.editing(path, serializer, options, loaded.value)
    private val before = Layer(layout(editing.tree, YamlTree.parse(loaded.text)))
    private val unapplied: SculkFailure?
    private val written: ConfigLoader.Written?
    private val draft: Layer

    init {
        before.layout.nodes.forEach { node -> node.node?.let { YamlTree.setOrigin(it, node.path) } }
        unapplied = ConfigLoader.guarded(path, "edit") { edits.forEach(editing::apply) } as? SculkFailure
        written = if (edits.isEmpty() || unapplied != null) null else ConfigLoader.Written(loaded, options, editing)
        draft = if (written == null) before else Layer(layout(editing.tree, written.after(editing.tree)))
    }

    /** The settings the editor shows, by path, with the draft applied. */
    public val fields: Map<String, ConfigField> get() = draft.shown

    /** The settings of the file itself the editor shows, by path. */
    public val saved: Map<String, ConfigField> get() = before.shown

    /** The lists, maps and optional sections with the draft applied, by path. */
    public val collections: Map<String, ConfigCollection> = draft.layout.collections.associateBy { it.path }

    /** The lists, maps and optional sections of the file itself. */
    public val held: List<ConfigCollection> get() = before.layout.collections

    /** Why the draft no longer applies to the file, or null while it does. */
    public val stale: SculkFailure? by lazy { unapplied?.let(::told) }

    /** The first problem a save of the draft would have with its values, or null. */
    public val problem: SculkFailure? by lazy {
        if (written == null) return@lazy null
        val context = DecodeContext(path.fileName.toString(), options.environment, options.module)
        val checked = ConfigLoader.guarded(path, "edit") { ConfigLoader.decode(editing.tree, serializer, options, context) }
        (checked as? SculkFailure)?.let(::told)
    }

    /**
     * Why the draft may not be saved through this filter, or null. A setting the filter keeps out, or one read from the
     * environment, keeps its value, its presence and its source text, unless it travels with its whole entry to a place
     * the filter answers alike. A new entry makes such settings only with their defaults, beside one the editor shows.
     */
    public val refusal: SculkFailure? by lazy { if (written == null) null else judge(written) }

    private val kept: Set<String> by lazy {
        val places = HashMap<String, MutableList<LayoutNode>>()
        for (node in draft.values.values) {
            val from = before.values[node.origin] ?: continue
            if (guarded(from)) places.getOrPut(from.path, ::ArrayList) += node
        }
        buildSet {
            places.values.forEach { copies ->
                val around = copies.map { copy -> copy.chain().mapTo(HashSet()) { it.path } }
                addAll(around.reduce { common, next -> common.apply { retainAll(next) } })
            }
        }
    }

    /** Whether the editor shows something at or inside [path], or would once a list, map or section there is filled. */
    public fun shows(path: String): Boolean = path in draft.visible

    /** Whether a setting the filter keeps out lies at or inside [path]. */
    public fun hides(path: String): Boolean = path in draft.hiding

    /** Whether deleting or clearing what is at [path] would take away a setting [refusal] protects. */
    public fun keeps(path: String): Boolean = path in kept

    /** Whether the editor would show a new entry at [path], judged by the settings its type can have. */
    public fun admits(path: String): Boolean = ConfigLoader.slot(serializer, options, path)?.let { mayHold(it, path) } ?: false

    /** What the draft holds at [path], read by [reader], as [ConfigFile.get] reads it. */
    public fun <E> get(path: String, reader: KSerializer<E>): SculkResult<E> = unapplied ?: ConfigLoader.guarded(this.path, "edit") {
        ConfigLoader.valueAt(this.path, serializer, options, editing.tree, path, reader)
    }

    /** [failure] as this editor may tell it: itself when its text can hold nothing the filter keeps out, else a [WithheldFailure]. */
    internal fun told(failure: SculkFailure): SculkFailure = when {
        failure !is InvalidConfig -> failure
        before.hiding.isEmpty() && draft.hiding.isEmpty() -> failure
        tells(failure) -> failure
        else -> WithheldFailure(failure)
    }

    // The decoder quotes only the value at its path and an edit only what the operator asked for; a rule may quote anything.
    private fun tells(failure: InvalidConfig): Boolean = when (failure.source) {
        InvalidConfig.Source.RULE -> false
        InvalidConfig.Source.EDIT -> failure.path !in draft.hiding || failure.path in draft.visible
        InvalidConfig.Source.VALUE -> failure.path in draft.visible && failure.path !in draft.hiding
    }

    private fun layout(tree: MappingNode, raw: Node?): ConfigLayout = ConfigLoader.layout(serializer, options, tree, raw, collect = true)

    private fun mayHold(slot: Slot, path: String): Boolean {
        val could = layouts.prospects(slot, path).take(PROSPECTS).iterator()
        // A type with no settings of its own, such as sealed choices alone, is nothing the filter speaks of.
        if (!could.hasNext()) return true
        return could.asSequence().any(editable)
    }

    private fun guarded(node: LayoutNode): Boolean = node.path in before.hiding || node.field?.fromEnvironment == true

    /** One layout as the filter judges it, asked once for each setting. */
    private inner class Layer(val layout: ConfigLayout) {
        val values: Map<String?, LayoutNode> = layout.nodes.filter { it.field != null }.associateBy { it.path }
        val shown = LinkedHashMap<String, ConfigField>()
        val visible = HashSet<String>()
        val hiding = HashSet<String>()

        init {
            for (node in layout.nodes) {
                val field = node.field
                if (field != null) {
                    if (editable(field)) shown[node.path] = field
                    mark(node, if (node.path in shown) visible else hiding)
                } else if (node.bare || (node.blank && mayHold(node.slot, node.path))) {
                    mark(node, visible)
                }
            }
        }

        // A path already marked has every path around it marked too.
        private fun mark(node: LayoutNode, paths: MutableSet<String>) {
            for (place in node.chain()) if (!paths.add(place.path)) return
        }
    }

    private fun judge(written: ConfigLoader.Written): SculkFailure? {
        val tree = typed()
        val after = Layer(layout(tree, written.after(tree)))
        val still = HashSet<String>()
        for (node in after.values.values) {
            val from = before.values[node.origin] ?: continue
            if (node.path != from.path && (node.path in after.hiding) != (from.path in before.hiding)) return KEPT_OUT.moved
            if (!guarded(from)) continue
            if (node.text != from.text || (from.written != null && node.written != from.written)) return about(from).changed
            still += from.path
        }
        before.values.values.firstOrNull { guarded(it) && it.path !in still }?.let { return about(it).deleted }
        return created(tree, after)
    }

    private fun about(node: LayoutNode) = if (node.path in before.hiding) KEPT_OUT else FROM_ENVIRONMENT

    /**
     * The draft as a save writes it, each key and value spelled by its type, so a key typed another way is judged by the
     * one it becomes. A draft that cannot be read is judged as it is; its save fails on that.
     */
    private fun typed(): MappingNode = try {
        editing.defaults(editing.tree).also { YamlTree.keepOrigins(editing.tree, it, respelled = true) }
    } catch (_: ConfigDecodingException) {
        editing.tree
    }

    private fun created(tree: MappingNode, after: Layer): SculkFailure? {
        fun fresh(node: LayoutNode) = node.made && node.origin == null
        val emptyEntries = after.layout.nodes.filter { node ->
            val held = node.parent?.slot?.shape
            node.blank && node.origin == null && (held == Shape.LIST || held == Shape.MAP)
        }
        if (emptyEntries.any { it.path !in after.visible }) return KEPT_OUT.added
        var open: Set<LayoutNode> =
            after.layout.nodes.filterTo(LinkedHashSet()) { node -> fresh(node) && node.chain().drop(1).none(::fresh) }
        // Each round compares the new entries with their defaults; what a default lacks, such as an optional section, is an
        // entry of its own in the next.
        while (open.isNotEmpty()) {
            if (open.any { it.path in after.hiding && it.path !in after.visible }) return KEPT_OUT.added
            val given = try {
                Layer(layout(defaultsAt(tree, open.filter { it.field == null }), null))
            } catch (_: ConfigDecodingException) {
                return KEPT_OUT.added
            }
            val made = given.layout.nodes.filter { it.made }.mapTo(HashSet()) { it.path }
            val next = LinkedHashSet<LayoutNode>()
            for (node in after.values.values) {
                if (node.path !in after.hiding || node.origin != null) continue
                val root = node.chain().firstOrNull { it in open } ?: continue
                val default = given.values[node.path]
                if (default == null) {
                    next += node.chain().takeWhile { it !== root }.last { it.made && it.path !in made }
                } else if (default.text != node.text) {
                    return KEPT_OUT.changed
                }
            }
            val roots = open.mapTo(HashSet()) { it.path }
            val dropped = given.values.values.any { node ->
                node.path in given.hiding && node.path !in after.values && node.chain().any { it.path in roots }
            }
            if (dropped) return KEPT_OUT.changed
            open = next
        }
        return null
    }

    /** [tree] with each of [sections] holding its class's defaults, as an insert makes it. */
    private fun defaultsAt(tree: MappingNode, sections: List<LayoutNode>): MappingNode {
        val scratch = YamlTree.copy(tree) as MappingNode
        for (section in sections) {
            val steps = ConfigPaths.parse(section.path) ?: continue
            TreeEdit.Replace(steps, editing.blank(section.slot)).apply(scratch, ConfigLoader.keys(options))
        }
        return editing.defaults(scratch)
    }

    private class Refusals(setting: String) {
        val changed = ProtectedSetting("change", setting)
        val moved = ProtectedSetting("move", setting)
        val deleted = ProtectedSetting("delete", setting)
        val added = ProtectedSetting("add", setting)
    }

    private companion object {
        val KEPT_OUT = Refusals("a setting this editor keeps out")
        val FROM_ENVIRONMENT = Refusals("a setting read from the environment")

        // Bounds how many settings of one empty list or map the filter is asked about, where maps keyed by large enums nest.
        const val PROSPECTS = 10_000
    }
}

/** A change refused because it would [verb] a setting an editor's filter protects; it never says which. */
@SculkInternal
public class ProtectedSetting internal constructor(verb: String, setting: String) : SculkFailure() {
    override val message: String = "it would $verb $setting; edit it in the file."
}

/**
 * A failure whose text may hold a setting an editor keeps out, so it is not told. [path] is where it is, to place a mark
 * on what encloses it, and is never shown itself.
 */
@SculkInternal
public class WithheldFailure internal constructor(private val failure: InvalidConfig) : SculkFailure() {
    public val path: String get() = failure.path
    override val message: String get() = "the configuration refuses this, for a reason that may involve a setting this editor keeps out."

    /** Whether [other] withholds the same failure. */
    public fun sameAs(other: WithheldFailure): Boolean = failure.message == other.failure.message
}
