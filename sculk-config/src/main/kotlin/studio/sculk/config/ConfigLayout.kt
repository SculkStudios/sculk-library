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
internal class ConfigLayout(val fields: List<ConfigField>, val collections: List<ConfigCollection>)

/**
 * Lists the settings of a configuration depth first, inside list and map entries too, reading their values from an
 * encoded tree, or, where it reads the environment, from `raw`, the file's own tree. Sealed choices and free-form
 * sections are left to the file. [resolve] reads a map key as the decoder does.
 */
internal class ConfigLayouts(private val module: SerializersModule, private val resolve: (String) -> String, private val collect: Boolean) {
    private val fields = mutableListOf<ConfigField>()
    private val collections = mutableListOf<ConfigCollection>()

    fun of(root: Slot, encoded: Node, raw: Node?): ConfigLayout {
        walk(root, "", encoded, raw, top = true)
        return ConfigLayout(fields.toList(), collections.toList())
    }

    /** What [ConfigEdit.Unchanged] compares for the value at [node]: its entries and values, secrets left out. */
    fun fingerprint(slot: Slot, path: String, node: Node?): String = digest(walk(slot, path, node, null, top = false))

    // Returns the value as text that differs whenever an entry, its order or a value differs, for fingerprints.
    private fun walk(slot: Slot, path: String, node: Node?, raw: Node?, top: Boolean): String = when (slot.shape) {
        Shape.SECTION -> section(slot, path, node as? MappingNode, raw as? MappingNode, top)
        Shape.LIST -> list(slot, path, node as? SequenceNode, raw as? SequenceNode)
        Shape.MAP -> map(slot, path, node as? MappingNode, raw as? MappingNode)
        Shape.VALUE -> value(slot, path, node as? ScalarNode, raw as? ScalarNode)
        null -> "?"
    }

    private fun section(slot: Slot, path: String, mapping: MappingNode?, raw: MappingNode?, top: Boolean): String {
        val at = collections.size
        val text = mapping?.let {
            ConfigSchema.elements(slot, module).joinToString("", "{", "}") { (key, child) ->
                frame(walk(child, ConfigPaths.key(path, key), YamlTree.get(mapping, key), raw?.let { YamlTree.get(it, key) }, top = false))
            }
        } ?: NULL
        if (!top && slot.nullable) add(at, slot, Shape.SECTION, path, mapping != null, emptyList(), emptyList(), null, text)
        return text
    }

    private fun list(slot: Slot, path: String, sequence: SequenceNode?, raw: SequenceNode?): String {
        val at = collections.size
        val entry = ConfigSchema.child(slot, Step.Index(0), module)
        val entries = sequence?.value?.indices?.map { ConfigPaths.index(path, it) }.orEmpty()
        val text = sequence?.value?.withIndex()?.joinToString("", "[", "]") { (index, item) ->
            frame(entry?.let { walk(it, entries[index], item, raw?.value?.getOrNull(index), top = false) } ?: "?")
        } ?: NULL
        add(at, slot, Shape.LIST, path, sequence != null, entries, emptyList(), entry, text)
        return text
    }

    private fun map(slot: Slot, path: String, mapping: MappingNode?, raw: MappingNode?): String {
        val at = collections.size
        val entry = ConfigSchema.child(slot, Step.Key(""), module)
        val keys = mapping?.value?.map { resolve(YamlTree.keyOf(it).orEmpty()) }.orEmpty()
        val entries = keys.map { ConfigPaths.key(path, it) }
        val text = mapping?.value?.withIndex()?.joinToString("", "{", "}") { (index, tuple) ->
            val written = raw?.value?.firstOrNull { YamlTree.keyOf(it)?.let(resolve) == keys[index] }?.valueNode
            frame(keys[index]) + frame(entry?.let { walk(it, entries[index], tuple.valueNode, written, top = false) } ?: "?")
        } ?: NULL
        add(at, slot, Shape.MAP, path, mapping != null, entries, keys, entry, text)
        return text
    }

    private fun value(slot: Slot, path: String, scalar: ScalarNode?, raw: ScalarNode?): String {
        val kind = checkNotNull(slot.kind) { "A single value has a kind." }
        val written = raw?.value
        val fromEnvironment = written != null && Placeholders.readsEnvironment(written)
        // The decoded value would hold what the environment supplied; an editor only ever sees the placeholder.
        val current = when {
            slot.secret -> ""
            fromEnvironment -> written
            else -> Placeholders.resolveLeniently(scalar?.value ?: "") { null }
        }
        fields += ConfigField(
            path,
            kind,
            slot.comment,
            slot.range,
            slot.choices,
            slot.annotations.any { it is NotBlank },
            slot.secret,
            current,
            fromEnvironment,
            slot.nullable,
        )
        return when {
            slot.secret -> "*"
            scalar == null || NodeDecoder.isNull(scalar) -> NULL
            else -> "'" + scalar.value
        }
    }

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
