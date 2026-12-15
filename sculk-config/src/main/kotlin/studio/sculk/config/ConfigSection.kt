package studio.sculk.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.NodeTuple
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import studio.sculk.annotation.SculkExperimental

/**
 * A section of a configuration file as plain values, for a type that reads its own shape: a
 * serializer calls `decoder.decodeSerializableValue(ConfigSection)` and gets the section as a map
 * whose values are `String`, `Long`, `Double`, `Boolean`, null, `List` and nested maps, in file
 * order, with environment placeholders resolved. Encoding takes a map of the same values (any
 * `Number`, `Collection` or `Map` with string keys) and writes it as a section.
 *
 * Only Sculk configuration files read and write it; any other format refuses it.
 */
@SculkExperimental
public object ConfigSection : KSerializer<Map<String, Any?>> {
    override val descriptor: SerialDescriptor =
        SerialDescriptor("studio.sculk.config.Section", MapSerializer(String.serializer(), String.serializer()).descriptor)

    override fun deserialize(decoder: Decoder): Map<String, Any?> =
        throw SerializationException("A ConfigSection is read only from a Sculk configuration file.")

    override fun serialize(encoder: Encoder, value: Map<String, Any?>): Unit =
        throw SerializationException("A ConfigSection is written only to a Sculk configuration file.")
}

/** Converts between YAML nodes and the plain values of a [ConfigSection]. */
internal object Sections {
    /** The values under [node], [resolve] reading text with its placeholders resolved. Throws [IllegalArgumentException] for a non-text key. */
    fun read(node: Node, resolve: (String) -> String): Any? = when (node) {
        is MappingNode -> node.value.associateTo(LinkedHashMap()) { tuple ->
            val key = tuple.keyNode as? ScalarNode ?: throw IllegalArgumentException("a section whose keys are text")
            key.value to read(tuple.valueNode, resolve)
        }

        is SequenceNode -> node.value.map { read(it, resolve) }

        is ScalarNode -> scalar(node, resolve)

        else -> throw IllegalArgumentException("a section, a list or a value")
    }

    private fun scalar(node: ScalarNode, resolve: (String) -> String): Any? = when {
        NodeDecoder.isNull(node) -> null
        !node.isPlain -> resolve(node.value)
        node.tag == Tag.BOOL -> node.value.lowercase() == "true"
        node.tag == Tag.INT -> node.value.toLongOrNull() ?: node.value
        node.tag == Tag.FLOAT -> node.value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: node.value
        else -> resolve(node.value)
    }

    /**
     * [value] as nodes; [text] turns a string into file text, escaping placeholders unless a migration writes it as
     * written, and [key] does the same for a section's keys.
     */
    fun write(value: Any?, key: (String) -> String = { it }, text: (String) -> String = Placeholders::escape): Node = when (value) {
        null -> YamlEncoding.scalar("null", Tag.NULL)

        is String -> YamlEncoding.text(text(value))

        is Boolean -> YamlEncoding.scalar(value.toString(), Tag.BOOL)

        is Byte, is Short, is Int, is Long -> YamlEncoding.scalar(value.toString(), Tag.INT)

        is Float, is Double -> YamlEncoding.scalar(value.toString(), Tag.FLOAT)

        is Map<*, *> -> YamlEncoding.map(
            value.entries.mapTo(mutableListOf()) { (name, inner) ->
                require(name is String) { "A ConfigSection's keys are text, not $name." }
                NodeTuple(YamlEncoding.text(key(name)), write(inner, key, text))
            },
        )

        is Collection<*> -> SequenceNode(Tag.SEQ, value.map { write(it, key, text) }, FlowStyle.BLOCK)

        else -> throw IllegalArgumentException(
            "A ConfigSection holds text, numbers, booleans, lists and sections, not ${value::class.simpleName}.",
        )
    }
}
