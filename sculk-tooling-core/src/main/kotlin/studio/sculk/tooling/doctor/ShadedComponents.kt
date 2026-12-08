package studio.sculk.tooling.doctor

import studio.sculk.annotation.SculkInternal

/**
 * Finds which resolved components went into a plugin jar by reading the jar, for build tools whose shading
 * step does not report what it included (Maven's shade plugin is configured in the POM, not by Sculk).
 */
@SculkInternal
public object ShadedComponents {
    /**
     * Whether any class of a component, given by its jar [componentEntries], is in [pluginEntries] at its own
     * path or at the path one of [relocations] moves it to. `module-info` and versioned classes are ignored.
     */
    public fun isShaded(pluginEntries: Set<String>, componentEntries: Collection<String>, relocations: List<Relocation>): Boolean {
        val moves = relocations.map { it.from.replace('.', '/') + "/" to it.to.replace('.', '/') + "/" }
        return componentEntries.asSequence()
            .filter { it.endsWith(".class") && !it.startsWith("META-INF/") && !it.endsWith("module-info.class") }
            .any { entry ->
                entry in pluginEntries ||
                    moves.any { (from, to) -> entry.startsWith(from) && to + entry.removePrefix(from) in pluginEntries }
            }
    }
}
