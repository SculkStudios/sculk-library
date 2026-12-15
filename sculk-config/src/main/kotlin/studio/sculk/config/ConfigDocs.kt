@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialInfo
import kotlinx.serialization.modules.SerializersModule
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigCollection.Shape
import studio.sculk.docs.DocsHistory
import studio.sculk.docs.DocsManifest

/**
 * When a config property appeared, what replaced it, and when it went away, for the docs manifest:
 * versions such as `2.0.0`, and for [deprecated] the key that replaces it. Empty parts are left out.
 */
@SculkExperimental
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class ConfigHistory(val since: String = "", val deprecated: String = "", val removed: String = "")

/**
 * Documents every key of the config [file] that [serializer] reads, with the values [defaults] writes,
 * without a file on disk: settings at their dotted paths, lists and maps as one key each with their
 * default entries, and the settings inside their entries at `key[].setting` and `key.*.setting`. Each
 * description is the property's `@Comment`; [ConfigHistory] gives `since`, `deprecated` and `removed`.
 * [options] is the block `ConfigFile.load` takes, for its serializers module.
 */
@SculkExperimental
public fun <T : Any> DocsManifest.Builder.config(
    file: String,
    serializer: KSerializer<T>,
    defaults: T,
    options: ConfigOptions<T>.() -> Unit = {},
) {
    val module = ConfigOptions<T>(file).apply(options).module
    val encoded = YamlEncoding.encode(serializer, defaults, module)
    config(ConfigDocs(file, module).of(ConfigSchema.root(serializer.descriptor, module), encoded))
}

/** Walks a configuration type with the tree its defaults encode to, listing one [DocsManifest.ConfigKey] per key. */
private class ConfigDocs(private val file: String, private val module: SerializersModule) {
    private val keys = mutableListOf<DocsManifest.ConfigKey>()

    fun of(root: Slot, encoded: Node): List<DocsManifest.ConfigKey> {
        walk(root, "", encoded, entry = false)
        return keys.toList()
    }

    // [entry] is true inside a list's or a map's entries, whose defaults belong to the collection, not the type.
    private fun walk(slot: Slot, path: String, node: Node?, entry: Boolean) {
        when (slot.shape) {
            Shape.SECTION -> {
                if (path.isNotEmpty() && slot.nullable) add(slot, path, "section", if (entry) null else value(node))
                ConfigSchema.elements(slot, module).forEach { (key, child) ->
                    walk(child, ConfigPaths.key(path, key), (node as? MappingNode)?.let { YamlTree.get(it, key) }, entry)
                }
            }

            Shape.LIST -> {
                add(slot, path, "list", if (entry) null else value(node))
                ConfigSchema.child(slot, Step.Index(0), module)?.takeIf { it.shape != Shape.VALUE }?.let { walk(it, "$path[]", null, true) }
            }

            Shape.MAP -> {
                add(slot, path, "map", if (entry) null else value(node))
                ConfigSchema.child(slot, Step.Key(""), module)?.takeIf { it.shape != Shape.VALUE }?.let { walk(it, "$path.*", null, true) }
            }

            Shape.VALUE -> add(slot, path, type(slot), if (entry || slot.secret) null else value(node))

            null -> add(slot, path, "section", if (entry) null else value(node))
        }
    }

    // A collection or section holding a secret anywhere shows no default, so no secret reaches the manifest.
    private fun add(slot: Slot, path: String, type: String, default: Any?) {
        val shown = if (default != null && ConfigSchema.holdsSecret(slot.descriptor, module)) null else default
        val history = slot.annotations.filterIsInstance<ConfigHistory>().firstOrNull()
        keys += DocsManifest.ConfigKey(
            file,
            path,
            type,
            shown,
            slot.comment.joinToString(" ").ifBlank { null },
            history?.let { DocsHistory(it.since.ifBlank { null }, it.deprecated.ifBlank { null }, it.removed.ifBlank { null }) }
                ?: DocsHistory.NONE,
        )
    }

    private fun type(slot: Slot): String = when {
        slot.secret -> "secret"

        else -> when (slot.kind) {
            ConfigField.Kind.TOGGLE -> "boolean"
            ConfigField.Kind.WHOLE -> "int"
            ConfigField.Kind.DECIMAL -> "decimal"
            ConfigField.Kind.CHOICE -> "choice"
            ConfigField.Kind.TEXT, null -> "string"
        }
    }

    // The encoded tree tags each scalar as it is written, so the tag decides its JSON type.
    private fun value(node: Node?): Any? = when (node) {
        null -> null

        is ScalarNode -> when {
            NodeDecoder.isNull(node) -> null
            node.tag == Tag.BOOL -> node.value.toBooleanStrictOrNull() ?: node.value
            node.tag == Tag.INT -> node.value.toLongOrNull() ?: node.value
            node.tag == Tag.FLOAT -> node.value.toDoubleOrNull() ?: node.value
            else -> Placeholders.resolveLeniently(node.value) { null }
        }

        is SequenceNode -> node.value.map(::value)

        is MappingNode -> node.value.associate { (YamlTree.keyOf(it) ?: "") to value(it.valueNode) }

        else -> null
    }
}
