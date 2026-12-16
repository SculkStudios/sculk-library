@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.modules.SerializersModule
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.NodeTuple
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental

/** A key the file has and the schema does not read, with the read key at its level it most likely meant. */
internal class UnknownKey(val path: String, val line: Int?, val nearest: String?)

/**
 * What every decoder in one decode shares: the file name for errors, the environment, the serializers
 * module, whether the annotations are checked, and the keys nothing read.
 */
internal class DecodeContext(
    val file: String,
    val environment: (String) -> String?,
    val module: SerializersModule,
    // Skips the annotations' checks, to fill a new entry with its defaults before the edits that complete it.
    val lenient: Boolean = false,
) {
    val unknownKeys: MutableList<UnknownKey> = mutableListOf()
}

/**
 * Decodes kotlinx-serializable values from a snakeyaml-engine node tree. Every error names the
 * dotted path and the line, and a value typed as a [studio.sculk.Secret] is never echoed back.
 */
internal abstract class NodeDecoder(protected val context: DecodeContext) : AbstractDecoder() {
    override val serializersModule: SerializersModule get() = context.module

    protected abstract val node: Node?
    protected abstract val path: String
    protected open val annotations: List<Annotation> get() = emptyList()
    protected var secret: Boolean = false

    /** Whether the value being read lies inside a property marked [SecretValue], so it is never echoed either. */
    protected open val concealed: Boolean get() = false

    private val rules: List<Annotation> get() = if (context.lenient) emptyList() else annotations

    protected fun fail(expected: String, received: String, at: Node? = node, where: String = path, hint: String? = null): Nothing =
        throw ConfigDecodingException(InvalidConfig(context.file, where, at?.line(), expected, received, hint))

    private fun scalar(expected: String, nullHint: String? = null): String {
        val current = node ?: fail(expected, "nothing", where = path)
        if (current !is ScalarNode) fail(expected, describe(current))
        if (isNull(current)) fail(expected, "null", hint = nullHint)
        return resolveScalar(current.value)
    }

    private fun resolveScalar(text: String): String = Placeholders.resolve(text, context.environment) { name ->
        fail("environment variable $name to be set", "it unset", hint = "Set $name or give a default: \${$name:-value}.")
    }

    protected fun received(text: String): String = if (secret || concealed) Secret.REDACTED else "'$text'"

    /** [node] for a message, a secret value as [Secret.REDACTED]. */
    protected fun shown(node: Node): String = if ((secret || concealed) && node is ScalarNode) Secret.REDACTED else describe(node)

    override fun decodeNotNullMark(): Boolean = node?.let { !isNull(it) } ?: false

    override fun decodeNull(): Nothing? = null

    override fun decodeString(): String {
        val text = scalar("text", nullHint = "Write '' for empty text, or quote the word: 'null'.")
        if (rules.any { it is NotBlank } && text.isBlank()) fail("text that is not blank", received(text))
        return text
    }

    override fun decodeBoolean(): Boolean {
        val text = scalar("true or false")
        return when (text.lowercase()) {
            "true", "yes", "on" -> true
            "false", "no", "off" -> false
            else -> fail("true or false", received(text))
        }
    }

    override fun decodeLong(): Long {
        val range = rules.filterIsInstance<Range>().firstOrNull()
        val expected = range?.let { "an integer between ${it.min} and ${it.max}" } ?: "an integer"
        val text = scalar(expected)
        val value = text.replace("_", "").toLongOrNull() ?: fail(expected, received(text))
        if (range != null && value !in range.min..range.max) fail(expected, received(text).trim('\''))
        return value
    }

    override fun decodeInt(): Int = decodeBounded(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    override fun decodeShort(): Short = decodeBounded(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong()).toShort()

    override fun decodeByte(): Byte = decodeBounded(Byte.MIN_VALUE.toLong(), Byte.MAX_VALUE.toLong()).toByte()

    private fun decodeBounded(min: Long, max: Long): Long {
        val value = decodeLong()
        if (value !in min..max) fail("an integer between $min and $max", received(value.toString()).trim('\''))
        return value
    }

    override fun decodeDouble(): Double = decodeDecimal { it.isFinite() }

    override fun decodeFloat(): Float = decodeDecimal { it.toFloat().isFinite() }.toFloat()

    /** A decimal, optionally with an exponent, that [fits] the type it is read into. */
    private fun decodeDecimal(fits: (Double) -> Boolean): Double {
        val range = rules.filterIsInstance<DecimalRange>().firstOrNull()
        val expected = range?.let { "a number between ${it.min} and ${it.max}" } ?: "a number"
        val text = scalar(expected)
        val plain = text.replace("_", "")
        val value = plain.takeIf { DECIMAL.matches(it) }?.toDoubleOrNull()?.takeIf(fits) ?: fail(expected, received(text))
        if (range != null && value !in range.min..range.max) fail(expected, received(text).trim('\''))
        return value
    }

    override fun decodeChar(): Char {
        val text = scalar("a single character")
        return text.singleOrNull() ?: fail("a single character", received(text))
    }

    override fun decodeEnum(enumDescriptor: SerialDescriptor): Int {
        val names = enumDescriptor.elementNames.toList()
        val expected = "one of ${names.joinToString { enumName(it) }}"
        val text = scalar(expected)
        val wanted = normalise(text)
        return names.indexOfFirst { normalise(it) == wanted }.takeIf { it >= 0 } ?: fail(expected, received(text))
    }

    override fun decodeInline(descriptor: SerialDescriptor): AbstractDecoder = this

    /** A value the type itself rejects, through `require` in its `init` or a serializer's own check, fails at its key. */
    override fun <T> decodeSerializableValue(deserializer: DeserializationStrategy<T>): T {
        if (deserializer === ConfigSection) {
            val current = node as? MappingNode ?: fail("a section", node?.let(::describe) ?: "nothing")
            val read = try {
                Sections.read(current) { text -> resolveScalar(text) }
            } catch (rejected: IllegalArgumentException) {
                fail(rejected.message ?: "a section", describe(current))
            }
            // The deserializer is ConfigSection itself, so T is ConfigSection.
            @Suppress("UNCHECKED_CAST")
            return read as T
        }
        val at = node
        val where = path
        secret = deserializer.descriptor.serialName == SECRET
        val chosen = Durations.reader(deserializer, serializersModule)
        return try {
            chosen.deserialize(this)
        } catch (rejected: IllegalArgumentException) {
            val found = at?.let(::shown) ?: "nothing"
            fail(rejected.message ?: "a value ${deserializer.descriptor.serialName} accepts", found, at, where)
        }
    }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder {
        val current = node
        val hidden = concealed
        return when (descriptor.kind) {
            StructureKind.LIST -> SequenceDecoder(
                context,
                current as? SequenceNode ?: fail("a list", current?.let(::shown) ?: "nothing"),
                path,
                hidden,
            )

            StructureKind.MAP -> MapDecoder(
                context,
                current as? MappingNode ?: fail("a section of keys", current?.let(::shown) ?: "nothing"),
                path,
                hidden,
            )

            is PolymorphicKind -> PolymorphicDecoder(
                context,
                current as? MappingNode ?: fail("a section with a 'type' key", current?.let(::shown) ?: "nothing"),
                path,
                descriptor,
                hidden,
            )

            else -> MappingDecoder(context, current as? MappingNode ?: emptyIfMissing(current), path, descriptor, ignoredKeys(), hidden)
        }
    }

    protected open fun ignoredKeys(): Set<String> = emptySet()

    private fun emptyIfMissing(current: Node?): MappingNode {
        if (current != null && !isNull(current)) fail("a section of keys", shown(current))
        return YamlTree.emptyMapping()
    }

    companion object {
        const val TYPE_KEY = "type"
        const val SECRET = "studio.sculk.Secret"
        private val NULLS = setOf("", "~", "null", "Null", "NULL")

        // YAML 1.2's decimal form; Java's parser alone would also take NaN, Infinity, hex and a d or f suffix.
        private val DECIMAL = Regex("[-+]?(\\.[0-9]+|[0-9]+(\\.[0-9]*)?)([eE][-+]?[0-9]+)?")

        fun isNull(node: Node): Boolean = node is ScalarNode && (node.tag == Tag.NULL || (node.isPlain && node.value in NULLS))

        /** Whether [text], written plain, reads as null. */
        fun isNullWord(text: String): Boolean = text in NULLS

        fun normalise(text: String): String = text.lowercase().replace("-", "").replace("_", "")

        fun describe(node: Node): String = when (node) {
            is ScalarNode -> "'${node.value}'"
            is SequenceNode -> "a list"
            is MappingNode -> "a section"
            else -> "a ${node.nodeType.name.lowercase()}"
        }
    }
}

/** 1-based line of a node, for messages. */
internal fun Node.line(): Int? = startMark.map { it.line + 1 }.orElse(null)

/** Decodes the single value at [node]. */
internal class ValueDecoder(
    context: DecodeContext,
    override val node: Node?,
    override val path: String,
    private val ignoredKeys: Set<String> = emptySet(),
    override val annotations: List<Annotation> = emptyList(),
) : NodeDecoder(context) {
    override val concealed: Boolean get() = annotations.any { it is SecretValue }

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int = error("A single value has no elements.")

    override fun ignoredKeys(): Set<String> = ignoredKeys
}

/** Decodes a class from a mapping, matching kebab-case keys; unknown keys are left for the file. */
internal class MappingDecoder(
    context: DecodeContext,
    private val mapping: MappingNode,
    private val basePath: String,
    descriptor: SerialDescriptor,
    ignoredKeys: Set<String>,
    private val inherited: Boolean = false,
) : NodeDecoder(context) {
    override val concealed: Boolean get() = inherited || annotations.any { it is SecretValue }

    private val entries: Map<String, NodeTuple> = mapping.value
        .mapNotNull { tuple -> YamlTree.keyOf(tuple)?.let { it to tuple } }
        .filter { it.first !in ignoredKeys }
        .toMap()
    private val keys = (0 until descriptor.elementsCount).map { kebab(descriptor.getElementName(it)) }
    private var index = -1
    override var node: Node? = null
    override var path: String = basePath
    override var annotations: List<Annotation> = emptyList()

    override fun endStructure(descriptor: SerialDescriptor) {
        (entries - keys.toSet()).forEach { (key, tuple) ->
            val nearest = nearestKey(key, keys)?.let { child(basePath, it) }
            context.unknownKeys += UnknownKey(child(basePath, key), tuple.keyNode.line(), nearest)
        }
    }

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        while (++index < descriptor.elementsCount) {
            val value = entries[keys[index]]?.valueNode
            if (value != null || !descriptor.isElementOptional(index)) {
                secret = false
                node = value
                path = ConfigPaths.key(basePath, keys[index])
                annotations = descriptor.getElementAnnotations(index)
                if (value == null && !descriptor.getElementDescriptor(index).isNullable) {
                    fail("a value for ${keys[index]}", "nothing", at = mapping, hint = "Add '${keys[index]}' to the file.")
                }
                return index
            }
        }
        return CompositeDecoder.DECODE_DONE
    }
}

/** Decodes a list from a sequence. */
internal class SequenceDecoder(
    context: DecodeContext,
    private val sequence: SequenceNode,
    private val basePath: String,
    override val concealed: Boolean = false,
) : NodeDecoder(context) {
    private var index = -1
    override var node: Node? = null
    override var path: String = basePath

    override fun decodeCollectionSize(descriptor: SerialDescriptor): Int = sequence.value.size

    override fun decodeSequentially(): Boolean = false

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        if (++index >= sequence.value.size) return CompositeDecoder.DECODE_DONE
        node = sequence.value[index]
        path = "$basePath[$index]"
        return index
    }
}

/** Decodes a map from a mapping: even indices are keys, odd are values. */
internal class MapDecoder(
    context: DecodeContext,
    private val mapping: MappingNode,
    private val basePath: String,
    private val inherited: Boolean = false,
) : NodeDecoder(context) {
    // A map's keys name its secrets and are shown; only its values are hidden.
    override val concealed: Boolean get() = inherited && index % 2 == 1

    private var index = -1
    override var node: Node? = null
    override var path: String = basePath

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        if (++index >= mapping.value.size * 2) return CompositeDecoder.DECODE_DONE
        val tuple = mapping.value[index / 2]
        val key = (tuple.keyNode as? ScalarNode)?.value ?: "?"
        node = if (index % 2 == 0) tuple.keyNode else tuple.valueNode
        path = if (index % 2 == 0) basePath else ConfigPaths.key(basePath, key)
        return index
    }
}

/**
 * Decodes a polymorphic value through kotlinx's public protocol: element 0 is the type, element 1
 * the value. The type comes from the section's `type` key and may be written as the subtype's
 * simple name in kebab case (`mysql` for `Storage.MySql`).
 */
internal class PolymorphicDecoder(
    context: DecodeContext,
    private val mapping: MappingNode,
    private val basePath: String,
    descriptor: SerialDescriptor,
    override val concealed: Boolean = false,
) : NodeDecoder(context) {
    private val subtypes = descriptor.getElementDescriptor(1).elementNames.toList()
    private val typeNode = mapping.value.firstOrNull { (it.keyNode as? ScalarNode)?.value == TYPE_KEY }?.valueNode
    private var index = -1
    override var node: Node? = null
    override var path: String = basePath

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        index++
        secret = false
        when (index) {
            0 -> {
                node = typeNode
                path = child(basePath, TYPE_KEY)
            }

            1 -> {
                node = mapping
                path = basePath
            }

            else -> return CompositeDecoder.DECODE_DONE
        }
        return index
    }

    override fun decodeString(): String {
        if (index != 0) return super.decodeString()
        val expected = "type to be one of ${subtypes.joinToString { typeName(it) }}"
        val requested = (typeNode as? ScalarNode)?.value ?: fail(expected, "no type", at = mapping, where = basePath)
        if (subtypes.isEmpty()) return requested
        return subtypes.firstOrNull { it == requested || normalise(typeName(it)) == normalise(requested) } ?: fail(expected, "'$requested'")
    }

    override fun ignoredKeys(): Set<String> = if (index == 1) setOf(TYPE_KEY) else emptySet()
}
