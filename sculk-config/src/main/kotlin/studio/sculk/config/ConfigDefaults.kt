@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.modules.SerializersModule
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigCollection.Shape

/**
 * Adds to each [MergeDefaults] map of a tree the shipped entries whose keys it lacks, through sections reached from
 * the top. [resolve] reads a key as the decoder does, so `${'$'}{NAME}` and the name it resolves to are the same key.
 */
internal class ConfigDefaults(private val module: SerializersModule, private val resolve: (String) -> String) {
    /**
     * Merges into [tree] from the shipped tree [shipped] gives, asked for only when a marked map is found; [added]
     * receives the path and value of each entry added.
     */
    fun merge(root: Slot, tree: MappingNode, shipped: () -> MappingNode, added: (String, Node) -> Unit) {
        val defaults by lazy(LazyThreadSafetyMode.NONE, shipped)
        walk(root, tree, "", { defaults }, added)
    }

    private fun walk(slot: Slot, node: MappingNode, path: String, shipped: () -> MappingNode?, added: (String, Node) -> Unit) {
        for ((key, child) in ConfigSchema.elements(slot, module)) {
            val present = YamlTree.get(node, key) as? MappingNode ?: continue
            val here = ConfigPaths.key(path, key)
            val inShipped = { shipped()?.let { YamlTree.get(it, key) } as? MappingNode }
            when {
                child.shape == Shape.MAP && child.annotations.any { it is MergeDefaults } -> {
                    val entries = inShipped() ?: continue
                    val held = present.value.mapNotNullTo(HashSet()) { tuple -> YamlTree.keyOf(tuple)?.let(resolve) }
                    for (tuple in entries.value) {
                        val entry = YamlTree.keyOf(tuple) ?: continue
                        if (resolve(entry) in held) continue
                        present.value.add(tuple)
                        added(ConfigPaths.key(here, entry), tuple.valueNode)
                    }
                }

                child.shape == Shape.SECTION -> walk(child, present, here, inShipped, added)
            }
        }
    }
}
