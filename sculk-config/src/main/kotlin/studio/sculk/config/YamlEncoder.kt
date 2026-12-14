@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.encoding.CompositeEncoder
import kotlinx.serialization.modules.SerializersModule
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.comments.CommentLine
import org.snakeyaml.engine.v2.comments.CommentType
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.common.ScalarStyle
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.NodeTuple
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import studio.sculk.annotation.SculkExperimental
import java.util.Optional

/** Encodes a value into a node tree with `@Comment` text on its keys. Defaults are always written. */
internal object YamlEncoding {
    fun <T> encode(serializer: SerializationStrategy<T>, value: T, module: SerializersModule): Node {
        var result: Node? = null
        serializer.serialize(RootEncoder(module) { result = it }, value)
        return checkNotNull(result) { "${serializer.descriptor.serialName} encoded to nothing." }
    }

    fun scalar(text: String, tag: Tag = Tag.STR): ScalarNode = ScalarNode(tag, text, ScalarStyle.PLAIN)

    /**
     * [value] as text that reads as the same text in the tree and in the printed file: quoted when, written plain, it
     * would read as something else, such as null, a number or a boolean.
     */
    fun text(value: String): ScalarNode {
        val style = if (readsAsText(value)) ScalarStyle.PLAIN else ScalarStyle.SINGLE_QUOTED
        return ScalarNode(Tag.STR, value, style)
    }

    private fun readsAsText(value: String): Boolean =
        !NodeDecoder.isNullWord(value) && value.lowercase() !in YAML_1_1_BOOLEANS && RESOLVER.resolve(value, true) == Tag.STR

    fun comments(lines: List<String>, blankLineFirst: Boolean = false): List<CommentLine> = buildList {
        if (blankLineFirst) add(CommentLine(Optional.empty(), Optional.empty(), "", CommentType.BLANK_LINE))
        lines.flatMap { it.lines() }.forEach { add(CommentLine(Optional.empty(), Optional.empty(), " $it", CommentType.BLOCK)) }
    }

    fun blankLine(): List<CommentLine> = comments(emptyList(), blankLineFirst = true)

    /** Whether [node] was encoded from a `Map`, whose keys are data rather than schema. */
    fun isMap(node: Node): Boolean = node.getProperty(MAP) == true

    fun map(tuples: MutableList<NodeTuple>): MappingNode = MappingNode(Tag.MAP, tuples, FlowStyle.BLOCK).apply { setProperty(MAP, true) }

    private const val MAP = "sculk.map"

    private val RESOLVER = LoadSettings.builder().build().schema.scalarResolver

    // YAML 1.2 reads these as text, but other readers of the file, Bukkit's YAML 1.1 among them, read them as booleans.
    private val YAML_1_1_BOOLEANS = setOf("y", "n", "yes", "no", "on", "off")
}

/** Encodes one value and hands the resulting node to [put]. */
internal open class NodeEncoder(final override val serializersModule: SerializersModule, private val put: (Node) -> Unit) :
    AbstractEncoder() {
    protected open fun place(node: Node) = put(node)

    override fun <T> encodeSerializableValue(serializer: SerializationStrategy<T>, value: T) {
        if (serializer === ConfigSection) return place(Sections.write(value))
        Durations.writer(serializer, serializersModule).serialize(this, value)
    }

    override fun encodeString(value: String) = place(YamlEncoding.text(Placeholders.escape(value)))

    override fun encodeBoolean(value: Boolean) = place(YamlEncoding.scalar(value.toString(), Tag.BOOL))

    override fun encodeLong(value: Long) = place(YamlEncoding.scalar(value.toString(), Tag.INT))

    override fun encodeInt(value: Int) = encodeLong(value.toLong())

    override fun encodeShort(value: Short) = encodeLong(value.toLong())

    override fun encodeByte(value: Byte) = encodeLong(value.toLong())

    override fun encodeDouble(value: Double) = place(YamlEncoding.scalar(value.toString(), Tag.FLOAT))

    override fun encodeFloat(value: Float) = place(YamlEncoding.scalar(value.toString(), Tag.FLOAT))

    override fun encodeChar(value: Char) = encodeString(value.toString())

    override fun encodeNull() = place(YamlEncoding.scalar("null", Tag.NULL))

    override fun encodeEnum(enumDescriptor: SerialDescriptor, index: Int) = encodeString(enumName(enumDescriptor.getElementName(index)))

    override fun encodeInline(descriptor: SerialDescriptor): AbstractEncoder = this

    override fun beginStructure(descriptor: SerialDescriptor): CompositeEncoder = when (descriptor.kind) {
        StructureKind.LIST -> SequenceEncoder(serializersModule, ::place)
        StructureKind.MAP -> MapEncoder(serializersModule, ::place)
        is PolymorphicKind -> PolymorphicEncoder(serializersModule, ::place)
        else -> MappingEncoder(serializersModule, ::place, topLevel = this is RootMarker)
    }
}

/** Marks the encoder for the whole file, whose keys get a blank line between commented sections. */
internal interface RootMarker

internal class RootEncoder(module: SerializersModule, put: (Node) -> Unit) :
    NodeEncoder(module, put),
    RootMarker

internal class MappingEncoder(module: SerializersModule, private val done: (Node) -> Unit, private val topLevel: Boolean) :
    NodeEncoder(module, {}) {
    private val tuples = mutableListOf<NodeTuple>()
    private var key: ScalarNode? = null

    override fun encodeElement(descriptor: SerialDescriptor, index: Int): Boolean {
        val lines = descriptor.getElementAnnotations(index).filterIsInstance<Comment>().flatMap { it.lines.asList() }
        key = YamlEncoding.scalar(kebab(descriptor.getElementName(index))).apply {
            if (lines.isNotEmpty()) blockComments = YamlEncoding.comments(lines, blankLineFirst = topLevel && tuples.isNotEmpty())
        }
        return true
    }

    override fun place(node: Node) {
        tuples += NodeTuple(checkNotNull(key) { "A value was encoded before its key." }, node)
    }

    override fun endStructure(descriptor: SerialDescriptor) = done(MappingNode(Tag.MAP, tuples, FlowStyle.BLOCK))
}

internal class SequenceEncoder(module: SerializersModule, private val done: (Node) -> Unit) : NodeEncoder(module, {}) {
    private val items = mutableListOf<Node>()

    override fun place(node: Node) {
        items += node
    }

    override fun endStructure(descriptor: SerialDescriptor) = done(SequenceNode(Tag.SEQ, items, FlowStyle.BLOCK))
}

internal class MapEncoder(module: SerializersModule, private val done: (Node) -> Unit) : NodeEncoder(module, {}) {
    private val tuples = mutableListOf<NodeTuple>()
    private var key: Node? = null

    override fun place(node: Node) {
        val pending = key
        if (pending == null) {
            key = node
        } else {
            tuples += NodeTuple(pending, node)
            key = null
        }
    }

    override fun endStructure(descriptor: SerialDescriptor) = done(YamlEncoding.map(tuples))
}

/** Writes a polymorphic value as its section with a leading `type` key. */
internal class PolymorphicEncoder(module: SerializersModule, private val done: (Node) -> Unit) : NodeEncoder(module, {}) {
    private var type: String? = null

    override fun encodeString(value: String) {
        type = typeName(value)
    }

    override fun <T> encodeSerializableElement(descriptor: SerialDescriptor, index: Int, serializer: SerializationStrategy<T>, value: T) {
        val section =
            YamlEncoding.encode(serializer, value, serializersModule) as? MappingNode
                ?: error("A polymorphic config value must encode to a section.")
        val typeTuple = NodeTuple(YamlEncoding.scalar(NodeDecoder.TYPE_KEY), YamlEncoding.scalar(checkNotNull(type)))
        done(MappingNode(Tag.MAP, mutableListOf(typeTuple).apply { addAll(section.value) }, FlowStyle.BLOCK))
    }

    override fun endStructure(descriptor: SerialDescriptor) = Unit
}
