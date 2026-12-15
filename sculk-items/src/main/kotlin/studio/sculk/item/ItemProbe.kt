package studio.sculk.item

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental

/**
 * What [CustomItems.probe] found: the ids that cannot be made, and those it could not try yet
 * because the plugins in [loading] have not finished loading their items. Immutable.
 */
@SculkExperimental
public class ItemProbe internal constructor(broken: Map<String, SculkFailure>, untried: Set<String>, loading: List<String>) {
    /** Each id that cannot be made, as written, with why, in the order probed. */
    public val broken: Map<String, SculkFailure> = broken.toMap()

    /** Ids not tried because the plugin that would make them is still loading; probe again once it has. */
    public val untried: Set<String> = untried.toSet()

    /** The plugins whose items were not loaded yet, such as `ItemsAdder`. */
    public val loading: List<String> = loading.toList()

    /** True when every id was made: none broken and none left untried. */
    public val isClean: Boolean get() = broken.isEmpty() && untried.isEmpty()

    override fun toString(): String = "ItemProbe(broken=${broken.keys}, untried=$untried)"
}
