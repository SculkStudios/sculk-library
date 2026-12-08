package studio.sculk.paper

import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.ThreadChecker
import studio.sculk.execution.WorldKey

/** Throws in development mode unless the calling thread owns [entity]; see [ThreadChecker.require]. */
@SculkExperimental
public fun ThreadChecker.requireOwner(entity: Entity, operation: String) {
    if (enabled) require(ExecutionContext.Entity(entity.ref), operation)
}

/** Throws in development mode unless the calling thread owns the region holding [location]. */
@SculkExperimental
public fun ThreadChecker.requireOwner(location: Location, operation: String) {
    if (!enabled) return
    val world = requireNotNull(location.world) { "$operation was given a location without a world." }
    require(ExecutionContext.Region.ofBlock(WorldKey(world.key.asString()), location.blockX, location.blockZ), operation)
}

/** Throws in development mode unless the calling thread owns the region holding [block]. */
@SculkExperimental
public fun ThreadChecker.requireOwner(block: Block, operation: String) {
    if (enabled) require(ExecutionContext.Region.ofBlock(WorldKey(block.world.key.asString()), block.x, block.z), operation)
}

/** Throws in development mode unless the calling thread is the global region, the main thread on Paper. */
@SculkExperimental
public fun ThreadChecker.requireGlobal(operation: String) {
    require(ExecutionContext.Global, operation)
}
