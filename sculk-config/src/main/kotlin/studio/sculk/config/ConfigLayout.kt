@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.modules.SerializersModule
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigCollection.Shape
import java.security.MessageDigest

/** The settings and collections of one value, as [ConfigFile.fields] and [ConfigFile.collections] list them. */
internal class ConfigLayout(val fields: List<ConfigField>, val collections: List<ConfigCollection>, val nodes: List<LayoutNode>)

/** One place of a [ConfigLayout], inside [parent]: a section, list, map or single value, with the [node] it was read from. */
internal class LayoutNode(val path: String, val parent: LayoutNode?, val slot: Slot, val node: Node?) {
    /** The setting here, for a single value, and its source text in the file. */
    var field: ConfigField? = null
    var written: String? = null

    /** Where its value was before any edit; null for one an edit made. */
    val origin: String? get() = node?.let(YamlTree::originOf)

    /** The typed value as text, null apart from the text `null`. It may be a secret: compare it, never show it. */
    val text: String? get() = (node as? ScalarNode)?.takeUnless(NodeDecoder::isNull)?.value

    /** Whether it is a section, list or map that holds nothing yet and can be filled. */
    val blank: Boolean = when (slot.shape) {
        Shape.SECTION -> slot.nullable && node !is MappingNode
        Shape.LIST -> (node as? SequenceNode)?.value.isNullOrEmpty()
        Shape.MAP -> (node as? MappingNode)?.value.isNullOrEmpty()
        Shape.VALUE, null -> false
    }

    /** Whether it is an entry whose type has no settings to list, such as one of sealed choices alone. */
    var bare: Boolean = false

    /** Whether it is a value, or a section that is set: what an edit makes as one, unlike the list or map around it. */
    val made: Boolean get() = this.field != null || (slot.shape == Shape.SECTION && node is MappingNode)

    /** This and every place it lies inside, the innermost first. */
    fun chain(): Sequence<LayoutNode> = generateSequence(this) { it.parent }
}

/**
 * Lists the settings of a configuration depth first, inside list and map entries too, reading their values from an
 * encoded tree, or, where it reads the environment, from `raw`, the file's own tree. Sealed choices and free-form
 * sections are left to the file. [resolve] reads a map key as the decoder does.
 */
internal class ConfigLayouts(private val module: SerializersModule, private val resolve: (String) -> String, private val collect: Boolean) {
    private val fields = mutableListOf<ConfigField>()
    private val collections = mutableListOf<ConfigCollection>()
    private val nodes = mutableListOf<LayoutNode>()

    fun of(root: Slot, encoded: Node, raw: Node?): ConfigLayout {
        walk(root, "", encoded, raw, null)
        return ConfigLayout(fields.toList(), collections.toList(), nodes.toList())
    }

    /**
     * The settings [slot] could have at [path], each holding an empty value: with one entry in every list inside, one in
     * every map for each key its type names or else a sample key, and every section set. Read from the type alone; a type
     * that holds itself is followed once.
     */
    fun prospects(slot: Slot, path: String, within: List<String> = emptyList()): Sequence<ConfigField> = sequence {
        val type = slot.descriptor.serialName.removeSuffix("?")
        when (slot.shape) {
            Shape.VALUE -> yield(field(slot, path, if (slot.secret) "" else zero(slot).value, fromEnvironment = false))

            Shape.LIST -> ConfigSchema.child(slot, Step.Index(0), module)?.let { entry ->
                yieldAll(prospects(entry, ConfigPaths.index(path, 0), within))
            }

            Shape.MAP -> ConfigSchema.child(slot, Step.Key(""), module)?.let { entry ->
                sampleKeys(ConfigSchema.key(slot, module)).forEach { yieldAll(prospects(entry, ConfigPaths.key(path, it), within)) }
            }

            Shape.SECTION -> if (within.count { it == type } < 2) {
                ConfigSchema.elements(slot, module).forEach { (key, child) ->
                    yieldAll(prospects(child, ConfigPaths.key(path, key), within + type))
                }
            }

            null -> Unit
        }
    }

    private fun sampleKeys(key: Slot): List<String> = when (key.kind) {
        ConfigField.Kind.CHOICE -> key.choices
        ConfigField.Kind.WHOLE -> listOf("0")
        ConfigField.Kind.TOGGLE -> listOf("true", "false")
        else -> listOf("key")
    }

    /** What [ConfigEdit.Unchanged] compares for the value at [node]: its entries and values, secrets left out. */
    fun fingerprint(slot: Slot, path: String, node: Node?): String = digest(walk(slot, path, node, null, null))

    // Returns the value as text that differs whenever an entry, its order or a value differs, for fingerprints.
    private fun walk(slot: Slot, path: String, node: Node?, raw: Node?, parent: LayoutNode?): String {
        val here = LayoutNode(path, parent, slot, node)
        if (slot.shape != null) nodes += here
        return when (slot.shape) {
            Shape.SECTION -> section(here, node as? MappingNode, raw as? MappingNode)
            Shape.LIST -> list(here, node as? SequenceNode, raw as? SequenceNode)
            Shape.MAP -> map(here, node as? MappingNode, raw as? MappingNode)
            Shape.VALUE -> value(here, node as? ScalarNode, raw as? ScalarNode)
            null -> "?"
        }
    }

    /** [walk] for an entry of the list or map at [parent]. */
    private fun entry(slot: Slot, path: String, node: Node?, raw: Node?, parent: LayoutNode): String {
        val at = nodes.size
        return walk(slot, path, node, raw, parent).also {
            val inside = nodes.subList(at, nodes.size)
            if (inside.isNotEmpty() && inside.none { it.field != null || it.blank || it.bare }) inside.first().bare = true
        }
    }

    private fun section(here: LayoutNode, mapping: MappingNode?, raw: MappingNode?): String {
        val (slot, path) = here.slot to here.path
        val at = collections.size
        val text = mapping?.let {
            ConfigSchema.elements(slot, module).joinToString("", "{", "}") { (key, child) ->
                frame(walk(child, ConfigPaths.key(path, key), YamlTree.get(mapping, key), raw?.let { YamlTree.get(it, key) }, here))
            }
        } ?: NULL
        if (path.isNotEmpty() && slot.nullable) add(at, slot, Shape.SECTION, path, mapping != null, emptyList(), emptyList(), null, text)
        return text
    }

    private fun list(here: LayoutNode, sequence: SequenceNode?, raw: SequenceNode?): String {
        val (slot, path) = here.slot to here.path
        val at = collections.size
        val entry = ConfigSchema.child(slot, Step.Index(0), module)
        val entries = sequence?.value?.indices?.map { ConfigPaths.index(path, it) }.orEmpty()
        val text = sequence?.value?.withIndex()?.joinToString("", "[", "]") { (index, item) ->
            frame(entry?.let { entry(it, entries[index], item, raw?.value?.getOrNull(index), here) } ?: "?")
        } ?: NULL
        add(at, slot, Shape.LIST, path, sequence != null, entries, emptyList(), entry, text)
        return text
    }

    private fun map(here: LayoutNode, mapping: MappingNode?, raw: MappingNode?): String {
        val (slot, path) = here.slot to here.path
        val at = collections.size
        val entry = ConfigSchema.child(slot, Step.Key(""), module)
        val keys = mapping?.value?.map { resolve(YamlTree.keyOf(it).orEmpty()) }.orEmpty()
        val entries = keys.map { ConfigPaths.key(path, it) }
        val written = raw?.value?.associate { YamlTree.keyOf(it)?.let(resolve) to it.valueNode }.orEmpty()
        val text = mapping?.value?.withIndex()?.joinToString("", "{", "}") { (index, tuple) ->
            frame(keys[index]) + frame(entry?.let { entry(it, entries[index], tuple.valueNode, written[keys[index]], here) } ?: "?")
        } ?: NULL
        add(at, slot, Shape.MAP, path, mapping != null, entries, keys, entry, text)
        return text
    }

    private fun value(here: LayoutNode, scalar: ScalarNode?, raw: ScalarNode?): String {
        val slot = here.slot
        val written = raw?.value
        val fromEnvironment = written != null && Placeholders.readsEnvironment(written)
        // The decoded value would hold what the environment supplied; an editor only ever sees the placeholder.
        val current = when {
            slot.secret -> ""
            fromEnvironment -> written
            else -> Placeholders.resolveLeniently(scalar?.value ?: "") { null }
        }
        val field = field(slot, here.path, current, fromEnvironment)
        fields += field
        here.field = field
        here.written = written
        return when {
            slot.secret -> "*"
            scalar == null || NodeDecoder.isNull(scalar) -> NULL
            else -> "'" + scalar.value
        }
    }

    private fun field(slot: Slot, path: String, current: String, fromEnvironment: Boolean) = ConfigField(
        path,
        checkNotNull(slot.kind) { "A single value has a kind." },
        slot.comment,
        slot.range,
        slot.choices,
        slot.annotations.any { it is NotBlank },
        slot.secret,
        current,
        fromEnvironment,
        slot.nullable,
    )

    private fun add(
        at: Int,
        slot: Slot,
        shape: Shape,
        path: String,
        present: Boolean,
        entries: List<String>,
        keys: List<String>,
        entry: Slot?,
        text: String,
    ) {
        if (!collect) return
        // Entries that are sealed choices or free-form sections cannot be built by an editor: they are left to the file.
        if (shape != Shape.SECTION && entry?.shape == null) return
        val key = if (shape == Shape.MAP) ConfigSchema.key(slot, module) else null
        collections.add(
            at,
            ConfigCollection(
                path,
                shape,
                slot.comment,
                slot.nullable || shape == Shape.SECTION,
                present,
                entries,
                keys,
                entry?.shape,
                entry?.kind,
                entry?.choices.orEmpty(),
                entry?.nullable ?: false,
                key?.kind,
                key?.choices.orEmpty(),
                digest(text),
            ),
        )
    }

    private fun frame(text: String): String = "${text.length}:$text"

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private companion object {
        const val NULL = "~"
    }
}
