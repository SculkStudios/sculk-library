@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.getPolymorphicDescriptors
import kotlinx.serialization.modules.SerializersModule
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.NodeTuple
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigCollection.Shape

/**
 * Finds the values of a tree that the type declares secret, a [ConfigSecret] or a value inside a [SecretValue]
 * property, in sections, lists, maps and sealed subtypes alike. Keys the type does not read are passed over, as nothing
 * says what they hold. [resolve] reads a map key as the decoder does.
 */
internal class ConfigSecrets(private val module: SerializersModule, private val resolve: (String) -> String) {
    /** The path of every secret value in [tree], in file order. */
    fun paths(root: Slot, tree: Node): List<String> = buildList {
        walk(root, tree, "") { path, _ ->
            add(path)
            null
        }
    }

    /**
     * [tree] with every secret value replaced by [Secret.REDACTED], keeping its comments; an empty value, null, and a
     * value that only names an environment variable, `${'$'}{NAME}`, are kept, as they reveal nothing.
     */
    fun redact(root: Slot, tree: MappingNode): MappingNode {
        walk(root, tree, "") { _, node ->
            val plain = node as? ScalarNode
            val harmless = plain != null && (NodeDecoder.isNull(plain) || plain.value.isEmpty() || BARE_PLACEHOLDER.matches(plain.value))
            if (harmless) null else YamlEncoding.text(Secret.REDACTED).also { YamlTree.copyComments(node, it) }
        }
        return tree
    }

    /** Visits each secret value under [node]; what [visit] returns takes the value's place. Returns [node]'s replacement. */
    private fun walk(slot: Slot, node: Node, path: String, visit: (String, Node) -> Node?): Node? {
        val descriptor = slot.descriptor
        when {
            slot.secret -> return visit(path, node)

            descriptor.isInline -> {
                val inner = ConfigSchema.slot(descriptor.getElementDescriptor(0), slot.annotations, module, slot.concealed)
                return walk(inner, node, path, visit)
            }

            descriptor.kind is PolymorphicKind -> subtype(slot, node)?.let { walk(it, node, path, visit) }

            // A free-form section inside a secret property is secret as a whole: nothing says which of its values are not.
            slot.shape == null -> return if (slot.concealed && !NodeDecoder.isNull(node)) visit(path, node) else null

            slot.shape == Shape.SECTION && node is MappingNode -> node.value.forEachIndexed { index, tuple ->
                val key = YamlTree.keyOf(tuple) ?: return@forEachIndexed
                val child = ConfigSchema.child(slot, Step.Key(key), module) ?: return@forEachIndexed
                walk(child, tuple.valueNode, ConfigPaths.key(path, key), visit)?.let { node.value[index] = NodeTuple(tuple.keyNode, it) }
            }

            slot.shape == Shape.LIST && node is SequenceNode -> {
                val entry = ConfigSchema.child(slot, Step.Index(0), module) ?: return null
                node.value.forEachIndexed { index, item ->
                    walk(entry, item, ConfigPaths.index(path, index), visit)?.let { node.value[index] = it }
                }
            }

            slot.shape == Shape.MAP && node is MappingNode -> {
                val entry = ConfigSchema.child(slot, Step.Key(""), module) ?: return null
                node.value.forEachIndexed { index, tuple ->
                    val key = resolve(YamlTree.keyOf(tuple) ?: return@forEachIndexed)
                    val replaced = walk(entry, tuple.valueNode, ConfigPaths.key(path, key), visit)
                    if (replaced != null) node.value[index] = NodeTuple(tuple.keyNode, replaced)
                }
            }
        }
        return null
    }

    /** The section of the subtype [node]'s `type` key names, as the decoder chooses it, or null when it names none. */
    private fun subtype(slot: Slot, node: Node): Slot? {
        val mapping = node as? MappingNode ?: return null
        val requested = (YamlTree.get(mapping, NodeDecoder.TYPE_KEY) as? ScalarNode)?.value ?: return null
        val descriptor = slot.descriptor
        val subtypes: List<SerialDescriptor> = if (descriptor.kind == PolymorphicKind.SEALED) {
            val choices = descriptor.getElementDescriptor(1)
            (0 until choices.elementsCount).map(choices::getElementDescriptor)
        } else {
            module.getPolymorphicDescriptors(descriptor)
        }
        val wanted = NodeDecoder.normalise(requested)
        val chosen = subtypes.firstOrNull { it.serialName == requested || NodeDecoder.normalise(typeName(it.serialName)) == wanted }
        return chosen?.let { Slot(it, it, slot.annotations, slot.concealed) }
    }

    private companion object {
        val BARE_PLACEHOLDER = Regex("""\$\{[A-Za-z_][A-Za-z0-9_]*}""")
    }
}
